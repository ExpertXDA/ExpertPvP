"""Literal/adversarial tests for the independent Python EPRB1 oracle only."""
import copy
import hashlib
import io
import json
from pathlib import Path
import struct
import unittest
import uuid

import replay_p5_reference as ref

VIEW = "00112233-4455-6677-8899-aabbccddeeff"
SOURCE = "10213243-5465-7687-98a9-bacbdcedfe0f"
RECORDING = "20314253-6475-8697-a8b9-cadbecfd0e1f"
GROUP_LITERAL = b'{"schemaVersion":1,"viewId":"00112233-4455-6677-8899-aabbccddeeff","revision":1,"operation":"RECORDED","privacy":"ORIGINAL","partial":false,"reason":"QA_SYNTHETIC_RECORDING","rounds":[],"segments":[]}'


def entry(kind, content_id, payload, flags=0):
    return struct.pack("<BBH16sQ32sI", kind, flags, 64, uuid.UUID(content_id).bytes,
                       len(payload), hashlib.sha256(payload).digest(), 0) + payload


def bundle(entries):
    total = 32 + sum(map(len, entries)) + 40
    header = struct.pack("<8sHHIIQI", ref.MAGIC, 1, 32, 0, len(entries), total, 0)
    prefix = header + b"".join(entries)
    return prefix + hashlib.sha256(prefix).digest() + ref.END_MAGIC


def grouped(body):
    return json.dumps(body, ensure_ascii=True, separators=(",", ":")).encode("utf-8")


def honest_trailer(data):
    return bytes(data[:-40]) + hashlib.sha256(data[:-40]).digest() + ref.END_MAGIC


class ReferenceTest(unittest.TestCase):
    def check(self, raw):
        return ref.inspect_stream(io.BytesIO(raw), len(raw))

    def invalid(self, raw):
        with self.assertRaises(ValueError):
            self.check(raw)

    def test_literal_header_uuid_endianness_and_empty_grouping(self):
        raw = bundle([entry(1, VIEW, GROUP_LITERAL)])
        # These are literal contract bytes, independent from a production encoder.
        self.assertEqual(200, len(GROUP_LITERAL))
        self.assertEqual(bytes.fromhex("455052420d0a1a0a010020000000000001000000500100000000000000000000"), raw[:32])
        self.assertEqual(bytes.fromhex("0100400000112233445566778899aabbccddeeff"), raw[32:52])
        self.assertEqual(bytes.fromhex("45505242454e4431"), raw[-8:])
        self.assertEqual("REFERENCE_STRUCTURE_VALID", self.check(raw)["status"])

    def test_every_truncation_rejects(self):
        raw = bundle([entry(1, VIEW, GROUP_LITERAL)])
        for length in range(len(raw)):
            with self.subTest(length=length):
                self.invalid(raw[:length])

    def test_header_mutations_with_honest_container_sha(self):
        seed = bundle([entry(1, VIEW, GROUP_LITERAL)])
        for offset, fmt, values in ((0, "B", (0,)), (8, "H", (0, 2)), (10, "H", (31, 33)),
                                    (12, "I", (1,)), (16, "I", (0, 770, 0xffffffff)),
                                    (20, "Q", (0, (1 << 63), (1 << 64)-1)), (28, "I", (1,))):
            for value in values:
                with self.subTest(offset=offset, value=value):
                    raw = bytearray(seed); struct.pack_into("<"+fmt, raw, offset, value)
                    self.invalid(honest_trailer(raw))

    def test_entry_mutations_with_honest_container_sha(self):
        seed = bundle([entry(1, VIEW, GROUP_LITERAL)])
        for offset, fmt, values in ((32, "B", (0, 5)), (33, "B", (1, 128)),
                                    (34, "H", (0, 63, 65)), (52, "Q", ((1 << 63), (1 << 64)-1)),
                                    (92, "I", (1,))):
            for value in values:
                with self.subTest(offset=offset, value=value):
                    raw = bytearray(seed); struct.pack_into("<"+fmt, raw, offset, value)
                    self.invalid(honest_trailer(raw))
        raw = bytearray(seed); raw[60] ^= 1
        self.invalid(honest_trailer(raw))

    def test_trailer_and_trailing_bytes_reject(self):
        seed = bundle([entry(1, VIEW, GROUP_LITERAL)])
        for offset in (-40, -1):
            raw = bytearray(seed); raw[offset] ^= 1; self.invalid(raw)
        self.invalid(seed+b"\0")

    def test_group_first_once_and_content_uuid(self):
        first = entry(1, VIEW, GROUP_LITERAL)
        self.invalid(bundle([first, first]))
        self.invalid(bundle([entry(3, SOURCE, b"{}"), first]))
        self.invalid(bundle([entry(1, SOURCE, GROUP_LITERAL)]))

    def test_group_closed_ordered_duplicate_utf8_and_ascii_unicode_escape(self):
        body = json.loads(GROUP_LITERAL)
        body["extra"] = False
        invalid = [grouped(body), GROUP_LITERAL.replace(b'"schemaVersion":1,', b'"schemaVersion":1,"schemaVersion":1,'),
                   GROUP_LITERAL.replace(b'"revision":1', b'"revision":true'),
                   GROUP_LITERAL.replace(b'"revision":1', b'"revision":1.0'),
                   GROUP_LITERAL.replace(b'"revision":1', b'"revision":9223372036854775808'),
                   GROUP_LITERAL.replace(b'"partial":false', b'"partial":0'),
                   GROUP_LITERAL.replace(b'"revision":1', b'"revision":NaN'),
                   GROUP_LITERAL.replace(b'QA_SYNTHETIC_RECORDING', b'\xff'),
                   GROUP_LITERAL.replace(b'QA_SYNTHETIC_RECORDING', br'\ud800'),
                   GROUP_LITERAL.replace(b'QA_SYNTHETIC_RECORDING', '\\u００４１'.encode('utf-8'))]
        ordered = json.loads(GROUP_LITERAL); ordered["schemaVersion"] = ordered.pop("schemaVersion")
        invalid.append(grouped(ordered))
        for payload in invalid:
            with self.subTest(payload=payload):
                self.invalid(bundle([entry(1, VIEW, payload)]))

    def test_group_literal_ranges_duplicate_rounds_and_full_snapshot_shape(self):
        original = json.loads(GROUP_LITERAL)
        original["rounds"] = [[SOURCE, 1, 10, 20, "UNKNOWN", "qa-profile", 1]]
        original["segments"] = [[RECORDING, SOURCE, 10, 20, 1, 2, True, "CAPTURE_PARTIAL"]]
        self.assertEqual(original, ref.decode_grouping(grouped(original)))
        cases = []
        duplicate = copy.deepcopy(original); duplicate["rounds"] *= 2; cases.append(duplicate)
        duplicate = copy.deepcopy(original); duplicate["segments"] *= 2; cases.append(duplicate)
        for index, value in ((1, 0), (2, -1), (3, 9), (4, "MAYBE"), (6, 0), (6, True)):
            bad = copy.deepcopy(original); bad["rounds"][0][index] = value; cases.append(bad)
        for index, value in ((2, -1), (3, 9), (4, 0), (5, 0), (6, 0)):
            bad = copy.deepcopy(original); bad["segments"][0][index] = value; cases.append(bad)
        for bad in cases:
            with self.subTest(bad=bad):
                with self.assertRaises(ref.Invalid):
                    ref.decode_grouping(grouped(bad))

    def test_group_surrogate_utf16_length_depth_and_no_path_fields(self):
        for operation in ("\0", "x"*65, "😀"*33):
            body = json.loads(GROUP_LITERAL); body["operation"] = operation
            with self.assertRaises(ref.Invalid):
                ref.decode_grouping(grouped(body))
        payload = GROUP_LITERAL.replace(b'"rounds":[]', b'"rounds":'+b'['*9+b']'*9)
        with self.assertRaises(ref.Invalid):
            ref.decode_grouping(payload)
        body = json.loads(GROUP_LITERAL); body["segments"] = [[RECORDING, SOURCE, "../../outside", 20, 1, 2, False, ""]]
        with self.assertRaises(ref.Invalid):
            ref.decode_grouping(grouped(body))

    def test_absurd_length_rejects_before_payload_read(self):
        seed = bytearray(bundle([entry(1, VIEW, GROUP_LITERAL)])); struct.pack_into("<Q", seed, 52, (1 << 64)-1)
        class Measured(io.BytesIO):
            maximum = 0
            def read(self, count=-1):
                self.maximum = max(self.maximum, count)
                return super().read(count)
        stream = Measured(honest_trailer(seed))
        with self.assertRaises(ref.Invalid):
            ref.inspect_stream(stream, len(seed))
        self.assertEqual(64, stream.maximum)

    def test_journal_and_companion_reference_presence(self):
        body = json.loads(GROUP_LITERAL)
        body["segments"] = [[RECORDING, SOURCE, 10, 20, 1, 2, True, "CAPTURE_PARTIAL"]]
        parsed = self.check(bundle([entry(1, VIEW, grouped(body))]))
        self.assertEqual([RECORDING], parsed["unresolvedRecordingReferences"])
        self.invalid(bundle([entry(1, VIEW, GROUP_LITERAL), entry(3, SOURCE, b"{}")]))


if __name__ == "__main__":
    unittest.main()
