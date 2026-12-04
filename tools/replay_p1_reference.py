"""Independent bounded EPRJ reference primitives. Never imports the Java codec.

This is test-only code, authored from the written wire contract. A successful
reference self-check is not evidence that the production reader/writer passed.
"""
from __future__ import annotations

from dataclasses import dataclass
import hashlib
import io
import json
import math
from pathlib import Path
import re
import struct
from typing import BinaryIO, Iterator
import zlib

MAX_FRAME = 1_048_576
MAX_FRAMES = 1_000_000
MAX_FILE = 536_870_912
MAX_MEMORY = 100_663_296
FRAME_TYPES = frozenset((1, 2, 3, 4, 10, 11, 12, 13, 14, 20, 21, 22, 30, 31, 40, 41, 50, 51))


class Invalid(ValueError):
    def __init__(self, code: str, offset: int = 0, detail: str = ""):
        self.code, self.offset, self.detail = code, offset, detail
        super().__init__(f"{code} at {offset}: {detail}")


def _crc_table() -> tuple[int, ...]:
    rows = []
    for value in range(256):
        for _ in range(8):
            value = (value >> 1) ^ (0x82F63B78 if value & 1 else 0)
        rows.append(value)
    return tuple(rows)


_CRC32C = _crc_table()


def crc32c(*parts: bytes | memoryview) -> int:
    state = 0xFFFFFFFF
    for part in parts:
        for byte in part:
            state = _CRC32C[(state ^ byte) & 255] ^ (state >> 8)
    return state ^ 0xFFFFFFFF


@dataclass
class Budget:
    limit: int = MAX_MEMORY
    current: int = 0
    peak: int = 0
    largest_request: int = 0

    def acquire(self, count: int) -> None:
        if count < 0 or count > self.limit - self.current:
            raise Invalid("MEMORY_LIMIT", detail=str(count))
        self.current += count
        self.peak = max(self.peak, self.current)
        self.largest_request = max(self.largest_request, count)

    def release(self, count: int) -> None:
        self.current -= count
        if self.current < 0:
            raise AssertionError("Reference budget release underflow")


class Cursor:
    def __init__(self, data: bytes | memoryview):
        self.data = memoryview(data)
        self.offset = 0

    @property
    def remaining(self) -> int:
        return len(self.data) - self.offset

    def take(self, count: int) -> memoryview:
        if count < 0 or count > self.remaining:
            raise Invalid("TRUNCATED", self.offset, f"need {count}, have {self.remaining}")
        start = self.offset
        self.offset += count
        return self.data[start:self.offset]

    def fixed(self, fmt: str):
        return struct.unpack("<" + fmt, self.take(struct.calcsize("<" + fmt)))[0]

    def u8(self) -> int:
        return self.fixed("B")

    def boolean(self) -> bool:
        value = self.u8()
        if value > 1:
            raise Invalid("BOOLEAN", self.offset - 1)
        return bool(value)

    def var(self, bits: int) -> int:
        if bits not in (32, 64):
            raise AssertionError("Reference varint width")
        value = 0
        for index in range((bits + 6) // 7):
            byte = self.u8()
            payload = byte & 127
            if payload >= 1 << min(7, bits - index * 7):
                raise Invalid("VARINT_OVERFLOW", self.offset - 1)
            value |= payload << (index * 7)
            if byte < 128:
                if index > 0 and payload == 0:
                    raise Invalid("VARINT_OVERLONG", self.offset - 1)
                return value
        raise Invalid("VARINT_OVERFLOW", self.offset)

    def natural(self, bits: int = 64, maximum: int | None = None) -> int:
        value = self.var(bits)
        limit = maximum if maximum is not None else (1 << (bits - 1)) - 1
        if value > limit:
            raise Invalid("SEMANTIC_RANGE", self.offset, str(value))
        return value

    def nullable(self, read):
        return read() if self.boolean() else None

    def enum(self, maximum: int, minimum: int = 0) -> int:
        value = self.u8()
        if not minimum <= value <= maximum:
            raise Invalid("ENUM", self.offset - 1, str(value))
        return value

    def zigzag(self, bits: int) -> int:
        value = self.var(bits)
        return (value >> 1) ^ -(value & 1)

    def text(self, limit: int) -> str:
        length = self.var(32)
        if length > limit:
            raise Invalid("STRING_LIMIT", self.offset, str(length))
        raw = self.take(length)
        try:
            return raw.tobytes().decode("utf-8", errors="strict")
        except UnicodeDecodeError as error:
            raise Invalid("UTF8", self.offset - length + error.start) from error

    def finite(self, width: int) -> float:
        value = self.fixed("f" if width == 32 else "d")
        if not math.isfinite(value):
            raise Invalid("NON_FINITE", self.offset)
        return value

    def eof(self) -> None:
        if self.remaining:
            raise Invalid("TRAILING_PAYLOAD", self.offset, str(self.remaining))


@dataclass(frozen=True)
class Header:
    major: int
    minor: int
    required_flags: int
    uuid_bytes: bytes
    created_ms: int
    protocol: int


def decode_header(data: bytes | memoryview) -> Header:
    if len(data) != 64:
        raise Invalid("HEADER_SIZE", detail=str(len(data)))
    magic, major, minor, size, flags, uid, created, unit, protocol, reserved = struct.unpack("<4sHHII16sqII16s", data)
    if magic != b"EPRJ":
        raise Invalid("MAGIC")
    if major != 1 or minor != 0:
        raise Invalid("UNSUPPORTED_VERSION", 4, f"{major}.{minor}")
    if size != 64:
        raise Invalid("HEADER_SIZE", 8, str(size))
    if flags != 1:
        raise Invalid("REQUIRED_FLAGS", 12, str(flags))
    if unit != 1000:
        raise Invalid("TIME_UNIT", 40, str(unit))
    if reserved != bytes(16):
        raise Invalid("RESERVED", 48)
    if protocol > 0x7FFFFFFF:
        raise Invalid("PROTOCOL_RANGE", 44)
    return Header(major, minor, flags, uid, created, protocol)


@dataclass(frozen=True)
class Frame:
    offset: int
    stored_length: int
    decoded_length: int
    kind: int
    codec: int
    required: bool
    sequence: int
    base_us: int
    payload: bytes
    skipped_optional: bool = False


def _exact(stream: BinaryIO, count: int, at: int) -> bytes:
    data = stream.read(count)
    if len(data) != count:
        raise Invalid("TRUNCATED", at, f"need {count}, have {len(data)}")
    return data


def decode_frame(header: bytes, stored: bytes, offset: int = 0, budget: Budget | None = None) -> Frame:
    if len(header) != 32:
        raise Invalid("FRAME_HEADER_SIZE", offset, str(len(header)))
    length, decoded, kind, codec, flags, sequence, base_us, checksum = struct.unpack("<IIHBBQQI", header)
    if length > MAX_FRAME or decoded > MAX_FRAME:
        raise Invalid("FRAME_LIMIT", offset, f"stored={length}, decoded={decoded}")
    if flags & ~1:
        raise Invalid("FRAME_FLAGS", offset + 11)
    if sequence > 0x7FFFFFFFFFFFFFFF or base_us > 0x7FFFFFFFFFFFFFFF:
        raise Invalid("SEMANTIC_RANGE", offset + 12)
    if len(stored) != length:
        raise Invalid("TRUNCATED", offset + 32)
    if kind not in FRAME_TYPES and flags & 1:
        raise Invalid("REQUIRED_TYPE", offset + 8, str(kind))
    if kind in FRAME_TYPES and kind not in (22, 31) and not flags & 1:
        raise Invalid("REQUIRED_CHANNEL_FLAG", offset + 11)
    if codec not in (0, 1):
        raise Invalid("CODEC", offset + 10, str(codec))
    if crc32c(header[:28], stored) != checksum:
        raise Invalid("CRC32C", offset + 28)
    if codec == 0 and length != decoded:
        raise Invalid("RAW_LENGTH", offset)
    if kind not in FRAME_TYPES:
        # An unknown optional channel has no known payload schema. CRC was checked;
        # skip its stored bytes without allocating/decompressing its declared body.
        return Frame(offset, length, decoded, kind, codec, False, sequence, base_us, stored, True)
    budget = budget or Budget()
    budget.acquire(length + decoded + 1)
    try:
        if codec == 0:
            payload = stored
        else:
            inflater = zlib.decompressobj()
            try:
                payload = inflater.decompress(stored, decoded + 1)
            except zlib.error as error:
                raise Invalid("DEFLATE", offset + 32, str(error)) from error
            if len(payload) != decoded:
                raise Invalid("DECODED_LENGTH", offset, f"actual={len(payload)}, expected={decoded}")
            if not inflater.eof:
                raise Invalid("DEFLATE_INCOMPLETE", offset)
            if inflater.unused_data or inflater.unconsumed_tail:
                raise Invalid("DEFLATE_TRAILING", offset)
        return Frame(offset, length, decoded, kind, codec, bool(flags & 1), sequence, base_us, payload)
    finally:
        budget.release(length + decoded + 1)


def frames(stream: BinaryIO, budget: Budget | None = None, file_limit: int = MAX_FILE) -> Iterator[Frame]:
    decode_header(_exact(stream, 64, 0))
    offset = 64
    count = 0
    previous_base_us = -1
    while True:
        header = stream.read(32)
        if not header:
            return
        if count >= MAX_FRAMES:
            raise Invalid("FRAME_COUNT", offset)
        if len(header) != 32:
            raise Invalid("TRUNCATED", offset)
        stored_length, decoded_length = struct.unpack_from("<II", header)
        # Check before stream.read or decompressor allocation.
        if stored_length > MAX_FRAME or decoded_length > MAX_FRAME:
            raise Invalid("FRAME_LIMIT", offset)
        if 32 + stored_length > file_limit - offset:
            raise Invalid("FILE_LIMIT", offset)
        stored = _exact(stream, stored_length, offset + 32)
        frame = decode_frame(header, stored, offset, budget)
        if frame.sequence != count:
            raise Invalid("FRAME_SEQUENCE", offset + 12, f"{frame.sequence} != {count}")
        if frame.base_us < previous_base_us:
            raise Invalid("FRAME_TIME_ORDER", offset + 20)
        previous_base_us = frame.base_us
        yield frame
        count += 1
        offset += 32 + stored_length


def scan(path: Path, file_limit: int = MAX_FILE) -> dict:
    if path.stat().st_size > file_limit:
        raise Invalid("FILE_LIMIT")
    budget = Budget()
    count = 0
    decoded_total = 0
    skipped = 0
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for frame in frames(stream, budget, file_limit):
            count += 1
            if frame.skipped_optional:
                skipped += 1
            else:
                decoded_total += frame.decoded_length
            digest.update(struct.pack("<HQQ", frame.kind, frame.sequence, frame.base_us))
            digest.update(frame.payload)
    return {"frames": count, "decodedBytes": decoded_total, "skippedOptionalFrames": skipped, "decodedStreamSha256": digest.hexdigest(),
            "budgetPeakBytes": budget.peak, "largestReservationBytes": budget.largest_request,
            "scope": "Independent framing/reference scan only; typed journal READY validation is separate"}


def frame_bytes(kind: int, payload: bytes, sequence: int = 0, base_us: int = 0,
                *, required: bool = True, codec: int = 0, declared_decoded: int | None = None) -> bytes:
    """Independent corpus authoring helper. Golden expected bytes must also be literal."""
    stored = zlib.compress(payload) if codec == 1 else payload
    decoded = len(payload) if declared_decoded is None else declared_decoded
    prefix = struct.pack("<IIHBBQQ", len(stored), decoded, kind, codec, int(required), sequence, base_us)
    return prefix + struct.pack("<I", crc32c(prefix, stored)) + stored


_KEY = re.compile(r"[a-z0-9_.-]+:[a-z0-9/._-]+\Z")


def _key(cursor: Cursor) -> str:
    key = cursor.text(256)
    if not _KEY.fullmatch(key):
        raise Invalid("RESOURCE_KEY", cursor.offset, key)
    return key


def _json_pairs(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise Invalid("JSON_DUPLICATE", detail=key)
        result[key] = value
    return result


def _json_shape(value, depth: int = 0) -> None:
    if depth > 8:
        raise Invalid("JSON_DEPTH")
    if isinstance(value, (dict, list)) and len(value) > 256:
        raise Invalid("JSON_COLLECTION")
    if isinstance(value, dict):
        for key, child in value.items():
            _json_shape(key, depth + 1)
            _json_shape(child, depth + 1)
    elif isinstance(value, list):
        for child in value:
            _json_shape(child, depth + 1)
    elif isinstance(value, str):
        try:
            value.encode("utf-8", errors="strict")
        except UnicodeEncodeError as error:
            raise Invalid("UTF8") from error
    elif isinstance(value, float) and not math.isfinite(value):
        raise Invalid("NON_FINITE_JSON")


def _meta(cursor: Cursor) -> dict:
    raw = cursor.text(65536)
    try:
        value = json.loads(raw, object_pairs_hook=_json_pairs,
                           parse_constant=lambda constant: (_ for _ in ()).throw(Invalid("NON_FINITE_JSON", detail=constant)))
    except (ValueError, RecursionError) as error:
        if isinstance(error, Invalid):
            raise
        raise Invalid("JSON", detail=str(error)) from error
    _json_shape(value)
    required = {"gameVersion", "modVersion", "formatFeatures", "dictionaryVersion", "capturePolicy", "privacyFlags"}
    optional = {"serverProfileId", "host", "resourcePackHashes"}
    if not isinstance(value, dict) or not required <= value.keys() or value.keys() - required - optional:
        raise Invalid("META_KEYS")
    for key in ("gameVersion", "modVersion", "serverProfileId"):
        if key in value and (not isinstance(value[key], str) or len(value[key].encode("utf-8")) > 256):
            raise Invalid("META_STRING", detail=key)
    if value["formatFeatures"] != ["payload-schema-1"] or type(value["dictionaryVersion"]) is not int or value["dictionaryVersion"] != 1:
        raise Invalid("META_FEATURES")
    if value["capturePolicy"] != "CLIENT_OBSERVED_BOUNDED":
        raise Invalid("META_CAPTURE_POLICY")
    privacy = value["privacyFlags"]
    protected = {"recordChat", "recordTokens", "recordHiddenInventories", "uploadTelemetry"}
    if not isinstance(privacy, dict) or not protected <= privacy.keys() or privacy.keys() - protected - {"anonymized"}:
        raise Invalid("META_PRIVACY")
    if any(privacy[key] is not False for key in protected) or ("anonymized" in privacy and type(privacy["anonymized"]) is not bool):
        raise Invalid("META_PRIVACY")
    if "host" in value:
        host = value["host"]
        if not isinstance(host, str) or len(host.encode("utf-8")) > 255 or not re.fullmatch(r"[A-Za-z0-9.\-:\[\]]+", host):
            raise Invalid("META_HOST")
    if "resourcePackHashes" in value and (not isinstance(value["resourcePackHashes"], list)
            or any(not isinstance(digest, str) or not re.fullmatch(r"[a-fA-F0-9]{64}", digest) for digest in value["resourcePackHashes"])):
        raise Invalid("META_PACK_HASHES")
    return value


def _equipment_key(cursor: Cursor) -> str:
    value = _key(cursor)
    if ".." in value:
        raise Invalid("EQUIPMENT_RESOURCE_KEY", cursor.offset)
    return value


def _equipment_descriptor(cursor: Cursor) -> dict:
    """Written schema1 visual selectors only; never NBT, ItemStack or Java data."""
    if cursor.natural(32) != 1:
        raise Invalid("EQUIPMENT_SCHEMA", cursor.offset)
    item, count = _equipment_key(cursor), cursor.natural(32)
    if count == 0:
        raise Invalid("EQUIPMENT_COUNT", cursor.offset)
    components = {}
    previous_tag = 0
    for _ in range(cursor.natural(32, 7)):
        tag = cursor.u8()
        if not previous_tag < tag <= 7:
            raise Invalid("EQUIPMENT_TAG", cursor.offset, str(tag))
        previous_tag = tag
        if tag in (1, 2):
            value = cursor.natural(32)
        elif tag == 3:
            value = cursor.fixed("I")
            if value & 0xFF000000:
                raise Invalid("EQUIPMENT_DYE_RGB", cursor.offset)
        elif tag == 4:
            value = [_equipment_key(cursor), _equipment_key(cursor)]
        elif tag == 5:
            value = cursor.boolean()
        elif tag == 6:
            value = _equipment_key(cursor)
        else:
            value = {"floats": [cursor.finite(32) for _ in range(cursor.natural(32, 64))],
                     "flags": [cursor.boolean() for _ in range(cursor.natural(32, 64))],
                     "strings": [cursor.text(128) for _ in range(cursor.natural(32, 64))],
                     "colors": [cursor.fixed("I") for _ in range(cursor.natural(32, 64))]}
        components[str(tag)] = value
    return {"item": item, "count": count, "components": components}


def _equipment_dictionary(cursor: Cursor) -> list[dict]:
    result, identities = [], set()
    resident = 0
    for _ in range(cursor.natural(32, 65535)):
        identity = cursor.natural(32, 65535)
        if identity == 0 or identity in identities:
            raise Invalid("EQUIPMENT_ID", cursor.offset)
        identities.add(identity)
        length = cursor.natural(32, 16384)
        resident += length
        if resident > 4 * 1024 * 1024:
            raise Invalid("EQUIPMENT_RESIDENT_LIMIT", cursor.offset)
        descriptor = Cursor(cursor.take(length))
        fields = _equipment_descriptor(descriptor)
        descriptor.eof()
        result.append({"id": identity, **fields, "encodedBytes": length})
    return result


def _packed_indices(palette: list, bits: int, data: bytes, cells: int) -> list[int]:
    expected_bits = (len(palette) - 1).bit_length() if palette else 0
    if bits != expected_bits or len(data) != (cells * bits + 7) // 8:
        raise Invalid("PACKED_LENGTH")
    if bits == 0:
        return [0] * cells
    packed = int.from_bytes(data, "little")
    if packed >> (cells * bits):
        raise Invalid("PACKED_PADDING")
    mask = (1 << bits) - 1
    indices = [(packed >> (bits * index)) & mask for index in range(cells)]
    if any(index >= len(palette) for index in indices):
        raise Invalid("PALETTE_INDEX")
    return indices


def _attachment(cursor: Cursor) -> dict:
    key, version = _key(cursor), cursor.natural(32)
    length = cursor.natural(32, 16384)
    raw = cursor.take(length).tobytes()
    # Unknown immutable visual data is opaque; no class loading or resource requests.
    return {"adapter": key, "version": version, "bytes": raw.hex()}


def _page(cursor: Cursor) -> dict:
    page_id = cursor.natural()
    digest_begin = cursor.offset
    palette = [cursor.natural(32, 65535) for _ in range(cursor.natural(32, 4096))]
    bits = cursor.u8()
    data = cursor.take(cursor.natural(32, 6144)).tobytes()
    mode = cursor.enum(2)
    mask = cursor.take(512).tobytes() if mode == 2 else b""
    presence = cursor.u8()
    if presence & ~15:
        raise Invalid("PAGE_PRESENCE")
    light = cursor.take(2048).tobytes() if presence & 1 else None
    sky = cursor.take(2048).tobytes() if presence & 2 else None
    biome = None
    if presence & 4:
        biome_palette = [_key(cursor) for _ in range(cursor.natural(32, 64))]
        if not biome_palette:
            raise Invalid("BIOME_PALETTE")
        biome_bits = cursor.u8()
        biome_data = cursor.take(cursor.natural(32, 48)).tobytes()
        biome = [_packed_indices(biome_palette, biome_bits, biome_data, 64), biome_palette]
    attachments = [_attachment(cursor) for _ in range(cursor.natural(32, 16))] if presence & 8 else []
    digest_end = cursor.offset
    digest = cursor.take(32).tobytes()
    if digest != hashlib.sha256(cursor.data[digest_begin:digest_end]).digest():
        raise Invalid("PAGE_SHA256")
    if mode == 1:
        if palette or bits or data:
            raise Invalid("EMPTY_PAGE")
        cells = [0] * 4096
    else:
        if not palette:
            raise Invalid("PAGE_PALETTE")
        indices = _packed_indices(palette, bits, data, 4096)
        cells = [palette[index] for index in indices]
        for index, state in enumerate(cells):
            known = mode == 0 or bool(mask[index // 8] & (1 << (index % 8)))
            if known == (state == 0):
                raise Invalid("KNOWN_MASK", detail=str(index))
    return {"id": page_id, "cells": cells, "mode": mode, "mask": mask.hex(), "digest": digest.hex(),
            "blockLight": None if light is None else light.hex(), "skyLight": None if sky is None else sky.hex(),
            "biome": biome, "attachments": attachments}


def _epoch(cursor: Cursor) -> dict:
    return {"epoch": cursor.natural(), "dimension": _key(cursor),
            "origin": [cursor.fixed("q") for _ in range(3)], "reason": cursor.enum(19),
            "round": cursor.nullable(cursor.natural)}


def _section_ref(cursor: Cursor) -> dict:
    return {"epoch": cursor.natural(), "pos": [cursor.zigzag(32) for _ in range(3)], "incarnation": cursor.natural()}


def _section(cursor: Cursor) -> dict:
    result = _section_ref(cursor)
    result.update(page=cursor.natural(), captureUs=cursor.natural(), captureSeq=cursor.natural(),
                  coverageStart=cursor.natural(), coverageEnd=cursor.nullable(cursor.natural),
                  coverage=cursor.enum(3), reason=cursor.enum(19), fidelity=cursor.natural(64, (1 << 20) - 1))
    if result["coverageEnd"] is not None and result["coverageEnd"] < result["coverageStart"]:
        raise Invalid("COVERAGE_INTERVAL")
    return result


def _track(cursor: Cursor) -> tuple[int, int]:
    return cursor.natural(), cursor.natural()


# Frozen schema1 supplement: these are explicit wire type IDs, never Java enum ordinals.
_COMBAT_MASKS = {1: 0xF0, 2: 0x80, 3: 0x01, 4: 0x0E, 5: 0x08, 6: 0, 7: 0x0A, 8: 0}


def _combat_track(cursor: Cursor) -> tuple[int, int]:
    track = _track(cursor)
    if track[0] == 0:
        raise Invalid("COMBAT_TRACK", cursor.offset)
    return track


def _combat(cursor: Cursor) -> dict:
    event_type = cursor.enum(8, 1)
    actor = cursor.nullable(lambda: _combat_track(cursor))
    target = cursor.nullable(lambda: _combat_track(cursor))
    mask = cursor.natural()
    if mask & ~_COMBAT_MASKS[event_type]:
        raise Invalid("COMBAT_MASK", cursor.offset, f"type={event_type}, mask={mask:#x}")
    if bool(mask & 0x20) != bool(mask & 0x40):
        raise Invalid("COMBAT_DISTANCE_PAIR", cursor.offset)
    values = {}
    for bit in range(8):
        if not mask & (1 << bit):
            continue
        if bit < 5:
            value = cursor.finite(32)
            if bit == 2 and value <= 0 or bit == 4 and not 0 <= value <= 1:
                raise Invalid("COMBAT_SCALAR", cursor.offset, str(bit))
            if bit in (0, 1, 3) and value < 0 and not (bit == 3 and event_type == 5):
                raise Invalid("COMBAT_SCALAR", cursor.offset, str(bit))
        elif bit == 5:
            value = cursor.finite(64)
            if value < 0:
                raise Invalid("COMBAT_SCALAR", cursor.offset, "distance")
        elif bit == 6:
            value = cursor.enum(3, 1)
        else:
            value = cursor.enum(2)
        values[str(bit)] = value
    return {"type": event_type, "actor": actor, "target": target, "values": values,
            "provenance": cursor.enum(7), "quality": cursor.enum(4), "source": cursor.nullable(cursor.natural)}


def _rotation(cursor: Cursor) -> list[int]:
    yaw, pitch = cursor.fixed("H"), cursor.fixed("h")
    if pitch == -32768:
        raise Invalid("PITCH")
    return [yaw, pitch]


def _absolute_pose(cursor: Cursor) -> dict:
    position = [cursor.finite(64) for _ in range(3)]
    return {"position": position, "rotation": _rotation(cursor), "bodyHead": [cursor.fixed("H"), cursor.fixed("H")]}


def _fields(cursor: Cursor, *, spawn: bool = False) -> dict:
    mask = cursor.natural(64, (1 << 11) - 1)
    if spawn and mask & 7 != 7:
        raise Invalid("SPAWN_FIELDS")
    result = {}
    if mask & 1: result["position"] = [cursor.zigzag(32) for _ in range(3)]
    if mask & 2: result["rotation"] = _rotation(cursor)
    if mask & 4: result["bodyHead"] = [cursor.fixed("H"), cursor.fixed("H")]
    if mask & 8: result["velocity"] = [cursor.zigzag(32) for _ in range(3)]
    if mask & 16: result["pose"] = cursor.enum(17)
    if mask & 32:
        result["visibility"] = cursor.fixed("I")
        if result["visibility"] & ~15: raise Invalid("VISIBILITY_BITS")
    if mask & 64:
        bounds = [cursor.finite(32) for _ in range(6)]
        if any(bounds[axis] > bounds[axis + 3] or bounds[axis + 3] - bounds[axis] > 64 for axis in range(3)):
            raise Invalid("BOUNDS")
        result["bounds"] = bounds
    if mask & 128:
        result["scale"] = cursor.finite(32)
        if not 0 < result["scale"] <= 64: raise Invalid("SCALE")
    if mask & 256: result["ageUs"] = cursor.natural()
    if mask & 512: result["appearanceRef"] = cursor.natural()
    if mask & 1024: result["fidelity"] = cursor.natural(64, (1 << 20) - 1)
    return result


def _animation(cursor: Cursor) -> dict:
    result = {"channel": cursor.enum(5, 1), "startUs": cursor.natural(), "durationUs": cursor.natural(),
              "phase": cursor.finite(32), "hand": cursor.enum(2)}
    if not 0 <= result["phase"] <= 1: raise Invalid("ANIMATION_PHASE")
    mask = cursor.natural(32, 15)
    allowed = 3 if result["channel"] == 2 else 12 if result["channel"] == 5 else 0
    if mask & ~allowed: raise Invalid("ANIMATION_MASK")
    if result["channel"] == 2:
        if mask & 1:
            result["amplitude"] = cursor.finite(32)
            if not 0 <= result["amplitude"] <= 64: raise Invalid("ANIMATION_AMPLITUDE")
        if mask & 2:
            result["walkPhase"] = cursor.finite(32)
            if not 0 <= result["walkPhase"] <= 1: raise Invalid("ANIMATION_PHASE")
    if result["channel"] == 5:
        if mask & 4: result["remainingUseUs"] = cursor.natural()
        if mask & 8: result["action"] = cursor.enum(11)
    return result


def _entity(cursor: Cursor) -> dict:
    opcode = cursor.enum(6, 1)
    result = {"opcode": opcode, "track": _track(cursor)}
    if opcode == 1:
        result.update(type=cursor.natural(32, 4096), epoch=cursor.natural(), network=cursor.nullable(lambda: cursor.zigzag(32)),
                      uuid=cursor.nullable(lambda: cursor.take(16).hex()), fields=_fields(cursor, spawn=True))
    elif opcode == 2: result["fields"] = _fields(cursor)
    elif opcode == 3:
        mask = cursor.u8()
        if mask & ~63: raise Invalid("SLOT_MASK")
        result["equipment"] = {str(slot): cursor.natural(32, 65535) for slot in range(6) if mask & (1 << slot)}
    elif opcode == 4: result["animation"] = _animation(cursor)
    elif opcode == 5: result["absolute"] = _absolute_pose(cursor)
    else: result["reason"] = cursor.enum(19)
    return result


def _gap(cursor: Cursor) -> dict:
    scope = cursor.enum(3)
    # Frozen scopeReference is typed: all=null, epoch=V64, section=SectionRef, track=TrackRef.
    reference = None if scope == 0 else cursor.natural() if scope == 1 else _section_ref(cursor) if scope == 2 else _track(cursor)
    result = {"scope": scope, "reference": reference, "startUs": cursor.natural(), "endUs": cursor.nullable(cursor.natural),
              "firstMissingSeq": cursor.nullable(cursor.natural), "lastMissingSeq": cursor.nullable(cursor.natural),
              "reason": cursor.enum(19), "quality": cursor.enum(4)}
    return result


def _match(cursor: Cursor) -> dict:
    result = {"signal": cursor.enum(12, 1), "match": cursor.take(16).hex(), "round": cursor.nullable(cursor.natural),
              "epoch": cursor.nullable(cursor.natural), "profile": cursor.text(256), "profileVersion": cursor.natural(32),
              "rule": cursor.text(256), "source": cursor.enum(6), "confidence": cursor.finite(32)}
    if not 0 <= result["confidence"] <= 1: raise Invalid("CONFIDENCE")
    participants = []
    for _ in range(cursor.natural(32, 16)):
        participant = {"uuid": cursor.nullable(lambda: cursor.take(16).hex()), "track": cursor.nullable(lambda: _track(cursor)),
                       "display": cursor.nullable(lambda: cursor.text(128))}
        if participant["uuid"] is None and participant["track"] is None: raise Invalid("PARTICIPANT_IDENTITY")
        participants.append(participant)
    result.update(participants=participants, outcome=cursor.enum(3), reason=cursor.enum(19))
    return result


def _visual(cursor: Cursor) -> dict:
    scope = cursor.enum(2)
    ref = _track(cursor) if scope == 0 else _section_ref(cursor) if scope == 1 else cursor.natural()
    return {"scope": scope, "reference": ref, "attachment": _attachment(cursor)}


def _checkpoint_entity(cursor: Cursor) -> dict:
    # Checkpoint SPAWN body has no event opcode or temporal prefix; its TrackRef remains explicit.
    spawn = {"track": _track(cursor), "type": cursor.natural(32, 4096), "epoch": cursor.natural(),
             "network": cursor.nullable(lambda: cursor.zigzag(32)), "uuid": cursor.nullable(lambda: cursor.take(16).hex()),
             "fields": _fields(cursor, spawn=True)}
    merged = _fields(cursor)
    slot_mask = cursor.u8()
    if slot_mask & ~63: raise Invalid("SLOT_MASK")
    equipment = {str(slot): cursor.natural(32, 65535) for slot in range(6) if slot_mask & (1 << slot)}
    animations = [_animation(cursor) for _ in range(cursor.natural(32, 5))]
    if len({entry["channel"] for entry in animations}) != len(animations): raise Invalid("ANIMATION_DUPLICATE")
    return {"spawn": spawn, "fields": merged, "equipment": equipment, "animations": animations,
            "absolute": cursor.nullable(lambda: _absolute_pose(cursor)), "teleportEventSeq": cursor.natural(),
            "lastStamp": [cursor.natural() for _ in range(3)]}


def _checkpoint(cursor: Cursor) -> dict:
    return {"stamp": [cursor.natural() for _ in range(3)], "epoch": _epoch(cursor), "round": cursor.nullable(cursor.natural),
            "sections": [_section(cursor) for _ in range(cursor.natural(32, 512))],
            "entities": [_checkpoint_entity(cursor) for _ in range(cursor.natural(32, 256))],
            "boundaries": [_match(cursor) for _ in range(cursor.natural(32, 128))],
            "visuals": [_visual(cursor) for _ in range(cursor.natural(32, 256))],
            "gaps": [_gap(cursor) for _ in range(cursor.natural(32, 1024))]}


def decode_payload(kind: int, data: bytes, base_us: int = 0):
    """Independent schema1 payload oracle for the explicitly implemented fixture channels.

    Unsupported channels fail explicitly instead of being silently treated as valid.
    Full journal/lifetime/reference invariants are checked by the state oracle.
    """
    cursor = Cursor(data)
    if kind == 1:
        result = _meta(cursor)
    elif kind == 2:
        result = []
        for _ in range(cursor.natural(32, 65535)):
            identity, key = cursor.natural(32, 65535), _key(cursor)
            pairs = [(cursor.text(128), cursor.text(128)) for _ in range(cursor.natural(32, 64))]
            if pairs != sorted(pairs, key=lambda pair: pair[0].encode("utf-8")) or len(dict(pairs)) != len(pairs):
                raise Invalid("PROPERTY_ORDER")
            if identity == 0 or (identity == 1 and (key != "minecraft:air" or pairs)):
                raise Invalid("BLOCK_ID")
            result.append({"id": identity, "key": key, "properties": dict(pairs)})
    elif kind == 3:
        result = [{"id": cursor.natural(32, 4096), "type": _key(cursor), "adapter": _key(cursor),
                   "version": cursor.natural(32), "capabilities": cursor.natural(64, 127)}
                  for _ in range(cursor.natural(32, 4096))]
    elif kind == 4:
        result = _equipment_dictionary(cursor)
    elif kind == 11:
        result = [_page(cursor) for _ in range(cursor.natural(32, 64))]
    elif kind in (10, 12, 13, 14, 20, 21, 22, 30, 31, 41):
        result = []
        previous = (-1, -1)
        for _ in range(cursor.natural(32, 8192)):
            delta, sequence, tick = cursor.natural(), cursor.natural(), cursor.natural()
            time_us = base_us + delta
            if time_us > (1 << 63) - 1 or sequence <= previous[1] or time_us < previous[0]:
                raise Invalid("EVENT_ORDER")
            previous = time_us, sequence
            if kind == 10: body = _epoch(cursor)
            elif kind == 12: body = _section(cursor)
            elif kind in (13, 14):
                body = _section_ref(cursor)
                if kind == 13:
                    body.update(index=cursor.natural(32, 4095), before=cursor.natural(32, 65535), after=cursor.natural(32, 65535),
                                provenance=cursor.enum(7), correlation=cursor.nullable(cursor.natural))
                else: body["reason"] = cursor.enum(19)
            elif kind == 20: body = _entity(cursor)
            elif kind == 21:
                body = _combat(cursor)
                if body["source"] is not None and body["source"] > sequence:
                    raise Invalid("COMBAT_SOURCE_SEQUENCE", cursor.offset)
            elif kind == 22: body = _visual(cursor)
            elif kind == 30: body = _match(cursor)
            elif kind == 31:
                body = {"operation": cursor.enum(2, 1), "marker": cursor.natural(), "targetUs": cursor.natural(),
                        "targetEventSeq": cursor.nullable(cursor.natural), "rangeEndUs": cursor.nullable(cursor.natural),
                        "note": cursor.nullable(lambda: cursor.text(4096))}
            else: body = _gap(cursor)
            result.append({"timeUs": time_us, "eventSeq": sequence, "clientTickSeq": tick, "body": body})
    elif kind == 40:
        result = _checkpoint(cursor)
    elif kind == 50:
        result = {"checkpoints": [{"timeUs": cursor.natural(), "eventSeq": cursor.natural(), "offset": cursor.fixed("Q"),
                                    "epoch": cursor.natural()} for _ in range(cursor.natural(32, 8192))],
                  "rounds": [{"round": cursor.natural(), "startUs": cursor.natural(), "endUs": cursor.nullable(cursor.natural)}
                             for _ in range(cursor.natural(32, 8192))],
                  "epochs": [{"epoch": cursor.natural(), "startUs": cursor.natural(), "endUs": cursor.nullable(cursor.natural)}
                             for _ in range(cursor.natural(32, 8192))]}
    elif kind == 51:
        result = {"lastFrameSeq": cursor.natural(), "lastEventSeq": cursor.nullable(cursor.natural),
                  "totalFrames": cursor.natural(), "totalEvents": cursor.natural(), "totalFileBytes": cursor.fixed("Q"),
                  "reason": cursor.enum(19), "prefixSha256": cursor.take(32).hex()}
    else:
        raise Invalid("REFERENCE_CHANNEL_NOT_IMPLEMENTED", detail=str(kind))
    cursor.eof()
    return result


def inspect_journal(path: Path, file_limit: int = MAX_FILE) -> dict:
    """Independent typed scan for the implemented fixture channels, including footer/index truth.

    Metadata retained by this test oracle is deliberately capped to 8192 checkpoints;
    exceeding that is REFERENCE_FIXTURE_LIMIT, not a production format judgement.
    """
    size = path.stat().st_size
    if size > file_limit: raise Invalid("FILE_LIMIT")
    count, event_count, last_sequence, last_time, last_tick = 0, 0, 0, 0, 0
    checkpoints, epochs, rounds, blocks, pages = {}, {}, set(), {0}, set()
    equipment_ids, known_tracks, equipment_bytes = set(), set(), 0
    channel_counts, combat_types = {}, {}
    observed_gaps, explicit_baselines = [], {}
    checkpoint_watermark = [-1, -1, -1]
    index_started = False
    footer = None
    budget = Budget()
    with path.open("rb") as stream:
        for frame in frames(stream, budget, file_limit):
            if footer is not None: raise Invalid("AFTER_FOOTER", frame.offset)
            if count == 0 and frame.kind != 1: raise Invalid("META_FIRST", frame.offset)
            if count and frame.kind == 1: raise Invalid("META_REPEATED", frame.offset)
            if index_started and frame.kind not in (50, 51): raise Invalid("AFTER_INDEX", frame.offset)
            count += 1
            channel_counts[frame.kind] = channel_counts.get(frame.kind, 0) + 1
            if frame.skipped_optional:
                continue
            body = decode_payload(frame.kind, frame.payload, frame.base_us)
            if frame.kind == 2:
                for entry in body:
                    if entry["id"] in blocks: raise Invalid("DICTIONARY_REDEFINITION")
                    blocks.add(entry["id"])
            elif frame.kind == 4:
                for entry in body:
                    if entry["id"] in equipment_ids:
                        raise Invalid("EQUIPMENT_ID", frame.offset)
                    equipment_ids.add(entry["id"])
                    equipment_bytes += entry["encodedBytes"]
                    if len(equipment_ids) > 65535 or equipment_bytes > 4 * 1024 * 1024:
                        raise Invalid("EQUIPMENT_RESIDENT_LIMIT", frame.offset)
            elif frame.kind == 11:
                for page in body:
                    if page["id"] in pages or any(state not in blocks for state in page["cells"]):
                        raise Invalid("PAGE_REFERENCE")
                    pages.add(page["id"])
            elif frame.kind in (10, 12, 13, 14, 20, 21, 22, 30, 31, 41):
                for event in body:
                    if event["eventSeq"] <= last_sequence or event["timeUs"] < last_time or event["clientTickSeq"] < last_tick:
                        raise Invalid("EVENT_ORDER", frame.offset)
                    if event["timeUs"] < checkpoint_watermark[0] or event["clientTickSeq"] < checkpoint_watermark[2]:
                        raise Invalid("CHECKPOINT_WATERMARK", frame.offset)
                    last_sequence, last_time, last_tick = event["eventSeq"], event["timeUs"], event["clientTickSeq"]
                    event_count += 1
                    if frame.kind == 10:
                        epoch = event["body"]
                        if epoch["epoch"] in epochs: raise Invalid("EPOCH_REDEFINITION")
                        epochs[epoch["epoch"]] = event["timeUs"]
                        if epoch["round"] is not None: rounds.add(epoch["round"])
                    elif frame.kind == 12:
                        section = event["body"]
                        key = section["epoch"], tuple(section["pos"]), section["incarnation"]
                        explicit_baselines[key] = section
                    elif frame.kind == 20 and event["body"]["opcode"] == 1:
                        known_tracks.add(event["body"]["track"])
                        if len(known_tracks) > 65536:
                            raise Invalid("REFERENCE_FIXTURE_LIMIT", frame.offset, "historical track references")
                    elif frame.kind == 21:
                        combat = event["body"]
                        if any(track is not None and track not in known_tracks for track in (combat["actor"], combat["target"])):
                            raise Invalid("COMBAT_TRACK_REFERENCE", frame.offset)
                        combat_types[combat["type"]] = combat_types.get(combat["type"], 0) + 1
                    elif frame.kind == 30:
                        # Round identity is authoritative in MATCH_ROUND_EVENTS as well as epoch context.
                        boundary = event["body"]
                        if boundary["round"] is not None:
                            rounds.add(boundary["round"])
                    elif frame.kind == 41:
                        observed_gaps.append(event["body"])
            elif frame.kind == 40:
                if len(checkpoints) >= 8192: raise Invalid("REFERENCE_FIXTURE_LIMIT")
                if body["stamp"][1] > last_sequence or body["epoch"]["epoch"] not in epochs:
                    raise Invalid("CHECKPOINT_REFERENCE")
                if body["stamp"][0] < last_time or body["stamp"][2] < last_tick:
                    raise Invalid("CHECKPOINT_WATERMARK")
                checkpoint_watermark = body["stamp"]
                if any(gap not in body["gaps"] for gap in observed_gaps):
                    raise Invalid("CHECKPOINT_FORGOT_GAP")
                for section in body["sections"]:
                    if section["coverage"] != 1: continue
                    key = section["epoch"], tuple(section["pos"]), section["incarnation"]
                    for gap in observed_gaps:
                        reference = gap["reference"]
                        applies = gap["scope"] == 0 or gap["scope"] == 1 and reference == key[0]
                        applies |= gap["scope"] == 2 and (reference["epoch"], tuple(reference["pos"]), reference["incarnation"]) == key
                        if applies:
                            baseline = explicit_baselines.get(key)
                            if baseline is None or baseline["captureUs"] <= gap["startUs"] or baseline["coverageStart"] < baseline["captureUs"]:
                                raise Invalid("CHECKPOINT_UPGRADED_GAP")
                checkpoints[frame.offset] = (body["stamp"][0], body["stamp"][1], body["epoch"]["epoch"])
            elif frame.kind == 50:
                index_started = True
                previous = (-1, -1)
                for entry in body["checkpoints"]:
                    if checkpoints.get(entry["offset"]) != (entry["timeUs"], entry["eventSeq"], entry["epoch"]):
                        raise Invalid("INDEX_REFERENCE")
                    if (entry["timeUs"], entry["eventSeq"]) < previous: raise Invalid("INDEX_ORDER")
                    previous = entry["timeUs"], entry["eventSeq"]
                if any(entry["epoch"] not in epochs for entry in body["epochs"]) or any(entry["round"] not in rounds for entry in body["rounds"]):
                    raise Invalid("INDEX_RANGE_REFERENCE")
            elif frame.kind == 51:
                footer = body
                if not index_started: raise Invalid("FOOTER_WITHOUT_INDEX")
                if body["lastFrameSeq"] != count - 1 or body["totalFrames"] != count or body["totalEvents"] != event_count:
                    raise Invalid("FOOTER_TOTALS")
                if body["lastEventSeq"] != (last_sequence if event_count else None) or body["totalFileBytes"] != size:
                    raise Invalid("FOOTER_TOTALS")
                prefix_hash = hashlib.sha256()
                remaining = frame.offset
                with path.open("rb") as prefix:
                    while remaining:
                        block = prefix.read(min(65536, remaining))
                        if not block: raise Invalid("TRUNCATED")
                        prefix_hash.update(block)
                        remaining -= len(block)
                if body["prefixSha256"] != prefix_hash.hexdigest(): raise Invalid("FOOTER_SHA256")
    return {"status": "READY" if footer is not None else "RECOVERABLE", "frames": count, "events": event_count,
            "lastEventSeq": last_sequence if event_count else None, "checkpoints": len(checkpoints),
            "bytes": size, "managedScratchPeakBytes": budget.peak,
            "equipmentDescriptors": len(equipment_ids), "equipmentEncodedBytes": equipment_bytes,
            "knownHistoricalTracks": len(known_tracks), "framesByType": channel_counts, "combatEventsByType": combat_types,
            "scope": "Independent typed fixture oracle; implemented grammar, equipment bounds/combat masks, historical combat references, event order, checkpoint/index/footer checks; not a complete gameplay validator"}


def main() -> None:
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    parser.add_argument("--file-limit", type=int, default=MAX_FILE)
    parser.add_argument("--typed", action="store_true", help="Validate supported typed fixture channels, checkpoint/index/footer truth")
    args = parser.parse_args()
    try:
        report = inspect_journal(args.path, args.file_limit) if args.typed else scan(args.path, args.file_limit)
        print(json.dumps({"referenceStatus": "REFERENCE_ACCEPTED", **report}, sort_keys=True))
    except (Invalid, OSError) as error:
        print(json.dumps({"status": "REFERENCE_REJECTED", "code": getattr(error, "code", "IO"), "reason": str(error)}, sort_keys=True))
        raise SystemExit(2)


if __name__ == "__main__":
    main()
