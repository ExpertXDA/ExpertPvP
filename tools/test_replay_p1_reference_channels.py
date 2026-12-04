"""Literal/hostile schema1 equipment and combat reference tests, without Java imports.

Expected bytes/values come from the written frozen schema and its scalar/mask
supplement. Passing this Python self-check does not assign production acceptance.
"""
from __future__ import annotations

import struct
import unittest
import hashlib
import json
from pathlib import Path
import tempfile

import replay_p1_reference as wire


# These are byte literals, not output from a writer under test.
EQUIPMENT_MINIMAL = bytes.fromhex("010113010f6d696e6563726166743a73746f6e650100")
EQUIPMENT_ALL_COMPONENTS = bytes.fromhex(
    "01075b010d6d696e6563726166743a626f770207"
    "0103026403efab1200040e6d696e6563726166743a69726f6e106d696e6563726166743a73656e747279"
    "05010603653a7807020000a03f000020c002010001017802efcdab8900000000"
)
COMBAT_SELF_HEALTH = bytes.fromhex("0105070904010302000e0000a0410000204200000041070200")
COMBAT_DAMAGE_NULL_ACTOR = bytes.fromhex("010008010300010900010000204002020107")
COMBAT_ATTACK_SCALARS = bytes.fromhex("01000101010000f0010000003f00000000000029400302070200")


def natural(value: int) -> bytes:
    """Test-input construction only. Golden accepted payloads above stay literal."""
    result = bytearray()
    while value > 127:
        result.append((value & 127) | 128)
        value >>= 7
    return bytes(result + bytes([value]))


def descriptor(components: bytes = b"", count: int = 1, component_count: int = 0,
               item: bytes = b"e:x", schema: int = 1) -> bytes:
    return natural(schema) + natural(len(item)) + item + natural(count) + natural(component_count) + components


def equipment(raw: bytes, identity: int = 1, length: int | None = None) -> bytes:
    return b"\x01" + natural(identity) + natural(len(raw) if length is None else length) + raw


def combat(event_type: int, mask: int, scalars: bytes = b"", *, actor: bytes = b"\0", target: bytes = b"\0",
           sequence: int = 8, source: bytes = b"\0", suffix: bytes = b"\x07\x02") -> bytes:
    return (b"\x01\x00" + natural(sequence) + b"\x01" + bytes([event_type]) + actor + target
            + natural(mask) + scalars + suffix + source)


class ReferenceChannelsTest(unittest.TestCase):
    def invalid(self, kind: int, data: bytes, code: str) -> None:
        with self.assertRaises(wire.Invalid) as failure:
            wire.decode_payload(kind, data)
        self.assertEqual(code, failure.exception.code)

    def test_literal_equipment_minimal_and_all_visual_selectors(self):
        self.assertEqual([{"id": 1, "item": "minecraft:stone", "count": 1, "components": {}, "encodedBytes": 19}],
                         wire.decode_payload(4, EQUIPMENT_MINIMAL))
        self.assertEqual([{"id": 7, "item": "minecraft:bow", "count": 2, "encodedBytes": 91,
                           "components": {"1": 3, "2": 100, "3": 0x12ABEF,
                                          "4": ["minecraft:iron", "minecraft:sentry"], "5": True, "6": "e:x",
                                          "7": {"floats": [1.25, -2.5], "flags": [True, False], "strings": ["x"],
                                                "colors": [0x89ABCDEF, 0]}}}],
                         wire.decode_payload(4, EQUIPMENT_ALL_COMPONENTS))

    def test_equipment_no_invented_damage_relation_and_maximum_count(self):
        value = wire.decode_payload(4, equipment(descriptor(b"\x01\x03\x02\x00", count=0x7FFFFFFF, component_count=2)))[0]
        self.assertEqual(0x7FFFFFFF, value["count"])
        self.assertEqual({"1": 3, "2": 0}, value["components"])
        self.invalid(4, equipment(descriptor(count=0)), "EQUIPMENT_COUNT")
        self.invalid(4, equipment(descriptor(count=0x80000000)), "SEMANTIC_RANGE")

    def test_component_tags_are_single_bytes_sorted_unique_and_known(self):
        for tags, count in ((b"\x08", 1), (b"\x80\x01", 1), (b"\x01\0\x01\0", 2), (b"\x05\1\x01\0", 2)):
            with self.subTest(tags=tags.hex()):
                self.invalid(4, equipment(descriptor(tags, component_count=count)), "EQUIPMENT_TAG")
        self.invalid(4, equipment(descriptor(component_count=8)), "SEMANTIC_RANGE")
        self.invalid(4, equipment(descriptor(schema=2)), "EQUIPMENT_SCHEMA")
        self.invalid(4, equipment(descriptor(), identity=0), "EQUIPMENT_ID")

    def test_descriptor_length_is_bounded_and_both_inner_outer_eof_are_exact(self):
        raw = descriptor()
        self.invalid(4, equipment(raw, length=16385), "SEMANTIC_RANGE")
        self.invalid(4, equipment(raw, length=len(raw) + 1), "TRUNCATED")
        self.invalid(4, equipment(raw, length=len(raw) - 1), "TRUNCATED")
        self.invalid(4, equipment(raw + b"\0"), "TRAILING_PAYLOAD")
        self.invalid(4, equipment(raw) + b"\0", "TRAILING_PAYLOAD")
        self.invalid(4, b"\x02" + equipment(raw)[1:] + equipment(raw)[1:], "EQUIPMENT_ID")

    def test_custom_model_collection_caps_precede_content_reads(self):
        for prefix in (b"\x41", b"\0\x41", b"\0\0\x41", b"\0\0\0\x41"):
            with self.subTest(prefix=prefix.hex()):
                self.invalid(4, equipment(descriptor(b"\x07" + prefix, component_count=1)), "SEMANTIC_RANGE")
        self.invalid(4, equipment(descriptor(b"\x07\0\0\1\x81\1", component_count=1)), "STRING_LIMIT")
        self.invalid(4, equipment(descriptor(item=b"x" * 257)), "STRING_LIMIT")

    def test_custom_model_exact_collection_and_string_boundaries_are_accepted(self):
        selectors = (b"\x40" + struct.pack("<64f", *([.25] * 64)) + b"\x40" + b"\0\1" * 32
                     + b"\x40" + (b"\x80\x01" + b"x" * 128) * 64 + b"\x40" + b"\xff" * (64 * 4))
        value = wire.decode_payload(4, equipment(descriptor(b"\x07" + selectors, component_count=1), identity=65535))[0]["components"]["7"]
        self.assertEqual([.25] * 64, value["floats"])
        self.assertEqual([False, True] * 32, value["flags"])
        self.assertEqual(["x" * 128] * 64, value["strings"])
        self.assertEqual([0xFFFFFFFF] * 64, value["colors"])
        self.invalid(4, equipment(descriptor(), identity=65536), "SEMANTIC_RANGE")
        self.invalid(4, b"\x80\x80\x04", "SEMANTIC_RANGE")

    def test_custom_selector_floats_are_finite_and_boolean_is_strict(self):
        for bits in ("0000c07f", "0000807f", "000080ff", "0000c0ff"):
            with self.subTest(bits=bits):
                self.invalid(4, equipment(descriptor(b"\x07\1" + bytes.fromhex(bits) + b"\0\0\0", component_count=1)), "NON_FINITE")
        self.invalid(4, equipment(descriptor(b"\x05\x02", component_count=1)), "BOOLEAN")
        self.invalid(4, equipment(descriptor(b"\x07\0\1\x02\0\0", component_count=1)), "BOOLEAN")

    def test_equipment_keys_utf8_and_dye_do_not_accept_paths_or_argb(self):
        self.invalid(4, equipment(descriptor(item=b"e:../x")), "EQUIPMENT_RESOURCE_KEY")
        self.invalid(4, equipment(descriptor(item=b"E:x")), "RESOURCE_KEY")
        self.invalid(4, equipment(descriptor(item=b"\xff")), "UTF8")
        self.invalid(4, equipment(descriptor(b"\x03\0\0\0\xff", component_count=1)), "EQUIPMENT_DYE_RGB")
        self.invalid(4, equipment(descriptor(b"\x07\0\0\1\1\xff\0", component_count=1)), "UTF8")
        # Resource syntax is not URL interpretation. No lookup/fetch occurs in this parser.
        self.assertEqual("http://x", wire.decode_payload(4, equipment(descriptor(item=b"http://x")))[0]["item"])

    def test_literal_combat_self_health_nullable_actor_and_attack_scalars(self):
        self.assertEqual([{"timeUs": 105, "eventSeq": 7, "clientTickSeq": 9,
                           "body": {"type": 4, "actor": (3, 2), "target": None,
                                    "values": {"1": 20.0, "2": 40.0, "3": 8.0}, "provenance": 7, "quality": 2, "source": None}}],
                         wire.decode_payload(21, COMBAT_SELF_HEALTH, 100))
        self.assertEqual({"type": 3, "actor": None, "target": (9, 0), "values": {"0": 2.5},
                          "provenance": 2, "quality": 2, "source": 7}, wire.decode_payload(21, COMBAT_DAMAGE_NULL_ACTOR)[0]["body"])
        self.assertEqual({"4": .5, "5": 12.5, "6": 3, "7": 2}, wire.decode_payload(21, COMBAT_ATTACK_SCALARS)[0]["body"]["values"])

    def test_per_type_allowed_masks_and_all_optional_empty_body(self):
        # Literal written table, deliberately independent of the decoder's private table.
        allowed = {1: 0xF0, 2: 0x80, 3: 0x01, 4: 0x0E, 5: 0x08, 6: 0, 7: 0x0A, 8: 0}
        for event_type, mask in allowed.items():
            self.assertEqual({}, wire.decode_payload(21, combat(event_type, 0))[0]["body"]["values"])
            for bit in range(9):
                if not mask & (1 << bit):
                    with self.subTest(event_type=event_type, bit=bit):
                        self.invalid(21, combat(event_type, 1 << bit), "COMBAT_MASK")
        self.invalid(21, combat(9, 0), "ENUM")

    def test_combat_distance_requires_formula_and_rejects_bad_formula_hand(self):
        self.invalid(21, combat(1, 0x20), "COMBAT_DISTANCE_PAIR")
        self.invalid(21, combat(1, 0x40), "COMBAT_DISTANCE_PAIR")
        self.invalid(21, combat(1, 0x60, struct.pack("<d", 3) + b"\0"), "ENUM")
        self.invalid(21, combat(2, 0x80, b"\x03"), "ENUM")
        for formula in (1, 2, 3):
            self.assertEqual(formula, wire.decode_payload(21, combat(1, 0x60, struct.pack("<d", 1.5) + bytes([formula])))[0]["body"]["values"]["6"])
        for hand in (0, 1, 2):
            self.assertEqual(hand, wire.decode_payload(21, combat(2, 0x80, bytes([hand])))[0]["body"]["values"]["7"])
        self.assertEqual({"1": 1.0, "3": 8.0}, wire.decode_payload(21, combat(7, 0x0A, struct.pack("<ff", 1, 8)))[0]["body"]["values"])

    def test_combat_numeric_semantics_without_invented_health_maximum(self):
        for event_type, mask, value in ((3, 1, -1), (4, 2, -1), (4, 4, 0), (4, 8, -1), (7, 8, -1), (1, 16, -1), (1, 16, 1.01)):
            with self.subTest(event_type=event_type, mask=mask, value=value):
                self.invalid(21, combat(event_type, mask, struct.pack("<f", value)), "COMBAT_SCALAR")
        self.invalid(21, combat(1, 0x60, struct.pack("<d", -1) + b"\1"), "COMBAT_SCALAR")
        self.assertEqual(-2.5, wire.decode_payload(21, combat(5, 8, struct.pack("<f", -2.5)))[0]["body"]["values"]["3"])
        self.assertEqual({"1": 30.0, "2": 20.0}, wire.decode_payload(21, combat(4, 6, struct.pack("<ff", 30, 20)))[0]["body"]["values"])
        self.assertEqual(1e200, wire.decode_payload(21, combat(1, 0x60, struct.pack("<d", 1e200) + b"\3"))[0]["body"]["values"]["5"])

    def test_all_combat_float_channels_reject_nan_infinity(self):
        for event_type, mask in ((3, 1), (4, 2), (4, 4), (5, 8), (1, 16)):
            for bits in ("0000c07f", "0000807f", "000080ff"):
                with self.subTest(event_type=event_type, mask=mask, bits=bits):
                    self.invalid(21, combat(event_type, mask, bytes.fromhex(bits)), "NON_FINITE")
        for bits in ("000000000000f87f", "000000000000f07f", "000000000000f0ff"):
            self.invalid(21, combat(1, 0x60, bytes.fromhex(bits) + b"\1"), "NON_FINITE")

    def test_combat_nullable_and_source_sequence_are_checked_without_guessing_attribution(self):
        self.invalid(21, combat(4, 0, actor=b"\x02"), "BOOLEAN")
        self.invalid(21, combat(4, 0, actor=b"\x01\0\0"), "COMBAT_TRACK")
        self.invalid(21, combat(4, 0, source=b"\x01\x09"), "COMBAT_SOURCE_SEQUENCE")
        self.assertEqual(8, wire.decode_payload(21, combat(4, 0, source=b"\x01\x08"))[0]["body"]["source"])
        self.invalid(21, combat(4, 0, suffix=b"\x08\x02"), "ENUM")
        self.invalid(21, combat(4, 0, suffix=b"\x07\x05"), "ENUM")
        self.invalid(21, combat(4, 0) + b"\0", "TRAILING_PAYLOAD")

    def test_combat_temporal_overflow_and_event_order_are_not_hidden_by_new_channel(self):
        with self.assertRaises(wire.Invalid) as failure:
            wire.decode_payload(21, COMBAT_SELF_HEALTH, (1 << 63) - 1)
        self.assertEqual("EVENT_ORDER", failure.exception.code)
        one = combat(4, 0)
        self.invalid(21, b"\x02" + one[1:] + one[1:], "EVENT_ORDER")
        self.assertEqual([], wire.decode_payload(21, b"\0"))


class RoundIndexAuthorityTest(unittest.TestCase):
    HEADER = bytes.fromhex(
        "4550524a010000004000000001000000"
        "00112233445566778899aabbccddeeff"
        "0807060504030201e803000006030000"
        "00000000000000000000000000000000"
    )
    # Hand-authored: ROUND_START, match UUID, round3, epoch1, profile qa/v1, rule r, unknown source,
    # confidence1, no participants, unknown outcome/reason. Epoch below deliberately has null round.
    ROUND_START = bytes.fromhex("010002000300112233445566778899aabbccddeeff01030101027161010172000000803f000000")

    def journal(self, indexed_round: int) -> bytes:
        meta = json.dumps({"gameVersion": "1.21.11", "modVersion": "literal", "formatFeatures": ["payload-schema-1"],
                           "dictionaryVersion": 1, "capturePolicy": "CLIENT_OBSERVED_BOUNDED",
                           "privacyFlags": {"recordChat": False, "recordTokens": False, "recordHiddenInventories": False, "uploadTelemetry": False}}, separators=(",", ":")).encode()
        epoch = bytes.fromhex("010001000103653a64") + bytes(24) + b"\x01\x00"
        index = b"\x00\x01" + natural(indexed_round) + bytes.fromhex("000001010000")
        blobs = [wire.frame_bytes(1, natural(len(meta)) + meta, sequence=0), wire.frame_bytes(10, epoch, sequence=1),
                 wire.frame_bytes(30, self.ROUND_START, sequence=2), wire.frame_bytes(50, index, sequence=3)]
        prefix = self.HEADER + b"".join(blobs)
        footer_length = 46
        footer = bytes.fromhex("0401020502") + struct.pack("<Q", len(prefix) + 32 + footer_length) + b"\x0d" + hashlib.sha256(prefix).digest()
        self.assertEqual(footer_length, len(footer))
        return prefix + wire.frame_bytes(51, footer, sequence=4)

    def test_literal_match_round_declares_index_identity_when_epoch_round_is_null(self):
        boundary = wire.decode_payload(30, self.ROUND_START)[0]["body"]
        self.assertEqual(3, boundary["round"])
        self.assertEqual("00112233445566778899aabbccddeeff", boundary["match"])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "round-authority.eprj"
            path.write_bytes(self.journal(3))
            self.assertEqual("READY", wire.inspect_journal(path)["status"])

    def test_unannounced_round_is_still_rejected_not_globally_ignored(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "unannounced-round.eprj"
            path.write_bytes(self.journal(4))
            with self.assertRaises(wire.Invalid) as failure:
                wire.inspect_journal(path)
            self.assertEqual("INDEX_RANGE_REFERENCE", failure.exception.code)


if __name__ == "__main__":
    unittest.main(verbosity=2)
