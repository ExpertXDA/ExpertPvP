"""Independent bounded EPRB1 framing/grouping oracle from P5_TRANSPORT_FORMAT.md.

It imports no production Java encoder or transport implementation. Optional journal
validation delegates only to the earlier independent Python P1 fixture oracle.
Raw companion payloads are hashed, not accepted as a full companion-schema proof.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re
import struct
from types import SimpleNamespace
import uuid

MAGIC = bytes.fromhex("455052420d0a1a0a")
END_MAGIC = bytes.fromhex("45505242454e4431")
MAX_OPERATION = 2 * 1024**3 + 64 * 1024**2
MAX_JOURNAL = 2 * 1024**3
MAX_I63 = (1 << 63) - 1
LIMITS = {1: 1024**2, 2: MAX_JOURNAL, 3: 32 * 1024**2, 4: 1024**2}
GROUP_KEYS = ["schemaVersion", "viewId", "revision", "operation", "privacy", "partial", "reason", "rounds", "segments"]
UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")


class Invalid(ValueError):
    def __init__(self, code: str, offset: int = 0, detail: str = ""):
        self.code, self.offset = code, offset
        super().__init__(f"{code} at {offset}: {detail}")


def exact(stream, count: int, offset: int) -> bytes:
    data = stream.read(count)
    if len(data) != count:
        raise Invalid("TRUNCATED", offset)
    return data


def _text(value, maximum: int) -> str:
    if not isinstance(value, str) or "\0" in value:
        raise Invalid("GROUP_TEXT")
    try:
        units = len(value.encode("utf-16-le", errors="strict")) // 2
    except UnicodeEncodeError as error:
        raise Invalid("GROUP_SURROGATE") from error
    if units > maximum:
        raise Invalid("GROUP_TEXT_LIMIT")
    return value


def _integer(value, minimum: int = 0, maximum: int = MAX_I63) -> int:
    if type(value) is not int or not minimum <= value <= maximum:
        raise Invalid("GROUP_INTEGER")
    return value


def _uuid(value) -> str:
    if not isinstance(value, str) or UUID_RE.fullmatch(value) is None:
        raise Invalid("GROUP_UUID")
    return str(uuid.UUID(value))


def _boolean(value) -> bool:
    if type(value) is not bool:
        raise Invalid("GROUP_BOOLEAN")
    return value


def _pairs(rows):
    result = {}
    for key, value in rows:
        if key in result:
            raise Invalid("GROUP_DUPLICATE_KEY")
        result[key] = value
    return result


def _depth(raw: str) -> None:
    depth, quoted, escaped = 0, False, False
    for char in raw:
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char in "[{":
            depth += 1
            if depth > 8:
                raise Invalid("GROUP_DEPTH")
        elif char in "]}":
            depth -= 1


def decode_grouping(payload: bytes) -> dict:
    if len(payload) > LIMITS[1]:
        raise Invalid("GROUP_LIMIT")
    try:
        raw = payload.decode("utf-8", errors="strict")
        _depth(raw)
        def constant(value):
            raise Invalid("GROUP_NON_FINITE", detail=value)
        body = json.loads(raw, object_pairs_hook=_pairs, parse_constant=constant)
    except (UnicodeDecodeError, json.JSONDecodeError, RecursionError) as error:
        raise Invalid("GROUP_JSON") from error
    if not isinstance(body, dict) or list(body) != GROUP_KEYS:
        raise Invalid("GROUP_FIELDS_ORDER")
    if _integer(body["schemaVersion"], 1, 1) != 1:
        raise Invalid("GROUP_VERSION")
    body["viewId"] = _uuid(body["viewId"])
    _integer(body["revision"], 1)
    _text(body["operation"], 64)
    if body["privacy"] not in ("ORIGINAL", "HIDE_NAMES_HOST_TEXT"):
        raise Invalid("GROUP_PRIVACY")
    _boolean(body["partial"])
    _text(body["reason"], 1024)
    rounds, segments = body["rounds"], body["segments"]
    if not isinstance(rounds, list) or len(rounds) > 8192 or not isinstance(segments, list) or len(segments) > 256:
        raise Invalid("GROUP_COLLECTION")
    seen_rounds, seen_segments, sources = set(), set(), set()
    for row in rounds:
        if not isinstance(row, list) or len(row) != 7:
            raise Invalid("GROUP_ROUND_SHAPE")
        source = _uuid(row[0]); key = source, _integer(row[1], 1)
        if key in seen_rounds:
            raise Invalid("GROUP_DUPLICATE_ROUND")
        seen_rounds.add(key); sources.add(source)
        start = _integer(row[2])
        if row[3] is not None:
            _integer(row[3], start)
        if row[4] not in ("UNKNOWN", "WIN", "LOSS", "DRAW"):
            raise Invalid("GROUP_OUTCOME")
        _text(row[5], 128); _integer(row[6], 1, (1 << 31) - 1)
    for row in segments:
        if not isinstance(row, list) or len(row) != 8:
            raise Invalid("GROUP_SEGMENT_SHAPE")
        recording, source = _uuid(row[0]), _uuid(row[1])
        if recording in seen_segments:
            raise Invalid("GROUP_DUPLICATE_SEGMENT")
        seen_segments.add(recording); sources.add(source)
        start = _integer(row[2]); _integer(row[3], start)
        first = _integer(row[4], 1); _integer(row[5], first)
        _boolean(row[6]); _text(row[7], 512)
    if len(sources) > 256:
        raise Invalid("GROUP_SOURCE_LIMIT")
    return body


@dataclass(frozen=True)
class _SliceSource:
    path: Path
    offset: int
    length: int

    def stat(self):
        return SimpleNamespace(st_size=self.length)

    def open(self, mode):
        if mode != "rb":
            raise AssertionError("Independent slice is read-only")
        raw = self.path.open("rb"); raw.seek(self.offset)
        return _SliceInput(raw, self.length)


class _SliceInput:
    def __init__(self, raw, remaining):
        self.raw, self.remaining = raw, remaining

    def read(self, count=-1):
        count = self.remaining if count < 0 else min(count, self.remaining)
        result = self.raw.read(count); self.remaining -= len(result)
        return result

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.raw.close()


def inspect_bundle(path: Path, max_operation: int = MAX_OPERATION, journal_limit: int = MAX_JOURNAL,
                   verify_journals: bool = True) -> dict:
    size = path.stat().st_size
    if size > max_operation or size < 72:
        raise Invalid("OPERATION_LIMIT")
    with path.open("rb") as stream:
        report = inspect_stream(stream, size, journal_limit)
    if verify_journals:
        from replay_p1_reference import decode_payload, frames, inspect_journal
        for entry in report["entries"]:
            if entry["kind"] == 2:
                source = _SliceSource(path, entry["payloadOffset"], entry["bytes"])
                with source.open("rb") as input_stream:
                    first = next(frames(input_stream, file_limit=journal_limit), None)
                    if first is None or first.kind != 1 or decode_payload(1, first.payload)["gameVersion"] != "1.21.11":
                        raise Invalid("JOURNAL_GAME_VERSION", entry["payloadOffset"])
                proof = inspect_journal(source, journal_limit)
                expected = "RECOVERABLE" if entry["flags"] else "READY"
                if proof["status"] != expected:
                    raise Invalid("JOURNAL_PUBLICATION_MODE", entry["payloadOffset"])
                entry["independentJournal"] = proof
    if report["sha256"] != _file_sha(path):
        raise Invalid("INPUT_CHANGED")
    report["scope"] = "Independent EPRB framing, ordered closed grouping, payload/container hashes and P1 typed fixture oracle; raw companions are hashed only, not a companion-schema acceptance."
    return report


def inspect_stream(stream, size: int, journal_limit: int = MAX_JOURNAL) -> dict:
    if size < 72:
        raise Invalid("TRUNCATED")
    header = exact(stream, 32, 0)
    magic, version, header_size, flags, count, total, reserved = struct.unpack("<8sHHIIQI", header)
    if magic != MAGIC or version != 1 or header_size != 32 or flags or reserved:
        raise Invalid("HEADER")
    if not 1 <= count <= 769 or total > MAX_I63 or total != size:
        raise Invalid("HEADER_RANGE")
    digest = hashlib.sha256(header); offset = 32
    entries, keys, journal_ids, companion_sources = [], set(), set(), set()
    grouping = None
    for index in range(count):
        raw = exact(stream, 64, offset); digest.update(raw)
        kind, flags, entry_size, uid_raw, length, checksum, reserved = struct.unpack("<BBH16sQ32sI", raw)
        if kind not in LIMITS or entry_size != 64 or reserved or flags & ~(1 if kind == 2 else 0):
            raise Invalid("ENTRY_HEADER", offset)
        if (index == 0) != (kind == 1):
            raise Invalid("GROUP_FIRST_ONCE", offset)
        limit = min(LIMITS[kind], journal_limit) if kind == 2 else LIMITS[kind]
        if length > limit or length > MAX_I63 or length > size - offset - 64 - 40:
            raise Invalid("ENTRY_LENGTH", offset)
        uid = str(uuid.UUID(bytes=uid_raw)); key = kind, uid
        if key in keys:
            raise Invalid("DUPLICATE_ENTRY", offset)
        keys.add(key); payload_at = offset + 64
        item_hash = hashlib.sha256(); left = length; group = bytearray(); journal_header = bytearray()
        while left:
            chunk = exact(stream, min(65536, left), payload_at + length - left)
            left -= len(chunk); digest.update(chunk); item_hash.update(chunk)
            if kind == 1:
                group.extend(chunk)
            elif kind == 2 and len(journal_header) < 64:
                journal_header.extend(chunk[:64-len(journal_header)])
        if item_hash.digest() != checksum:
            raise Invalid("ENTRY_SHA256", offset)
        if kind == 1:
            grouping = decode_grouping(bytes(group))
            if grouping["viewId"] != uid:
                raise Invalid("GROUP_CONTENT_UUID", offset)
        elif kind == 2:
            from replay_p1_reference import decode_header
            header_info = decode_header(journal_header)
            if str(uuid.UUID(bytes=header_info.uuid_bytes)) != uid or header_info.protocol != 774:
                raise Invalid("JOURNAL_HEADER_ID_PROTOCOL", offset)
            journal_ids.add(uid)
            if len(journal_ids) > 256:
                raise Invalid("JOURNAL_COUNT", offset)
        else:
            companion_sources.add(uid)
        entries.append({"kind": kind, "flags": flags, "contentId": uid, "payloadOffset": payload_at,
                        "bytes": length, "sha256": checksum.hex()})
        offset = payload_at + length
    if offset + 40 != size:
        raise Invalid("TRAILING", offset)
    trailer = exact(stream, 40, offset)
    if trailer[:32] != digest.digest() or trailer[32:] != END_MAGIC:
        raise Invalid("TRAILER", offset)
    if stream.read(1):
        raise Invalid("TRAILING", size)
    expected = {str(uuid.UUID(row[0])) for row in grouping["segments"]}
    sources = {str(uuid.UUID(row[0])) for row in grouping["rounds"]} | {str(uuid.UUID(row[1])) for row in grouping["segments"]}
    if not companion_sources <= sources:
        raise Invalid("GROUP_ENTRY_REFERENCE")
    for item in entries:
        if item["kind"] == 2 and item["flags"]:
            if not grouping["partial"] or not any(str(uuid.UUID(row[0])) == item["contentId"] and row[6] for row in grouping["segments"]):
                raise Invalid("RECOVERED_GROUP_MUST_REMAIN_PARTIAL")
    whole_digest = digest.copy(); whole_digest.update(trailer)
    return {"status": "REFERENCE_STRUCTURE_VALID", "bytes": size, "sha256": whole_digest.hexdigest(), "grouping": grouping, "entries": entries,
            "journals": len(journal_ids), "unresolvedRecordingReferences": sorted(expected-journal_ids),
            "rawCompanionsSemanticallyValidated": False}


def _file_sha(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--max-operation", type=int, default=MAX_OPERATION)
    parser.add_argument("--journal-limit", type=int, default=MAX_JOURNAL)
    args = parser.parse_args()
    report = inspect_bundle(args.path, args.max_operation, args.journal_limit)
    report["referenceSourceSha256"] = _file_sha(Path(__file__))
    rendered = json.dumps(report, ensure_ascii=False, indent=2)
    if args.out:
        with args.out.open("x", encoding="utf-8") as output:
            output.write(rendered + "\n")
    else:
        print(rendered)


if __name__ == "__main__":
    main()
