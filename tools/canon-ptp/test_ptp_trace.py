"""Exercise the offline CLI with synthetic USBPcap records, never live devices."""

import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest

from ptp_trace import observe


SCRIPT = Path(__file__).resolve().with_name("ptp_trace.py")
PRIVATE = b"private-image-or-metadata"


def ptp(kind, code, tx, body=b""):
    return struct.pack("<IHHI", len(body) + 12, kind, code, tx) + body


def usb(data, endpoint=2, device=7, *, completion=None, transfer=3, status=0):
    if completion is None:
        completion = int(endpoint >= 128)
    return struct.pack("<HQIHBHHBBI", 27, 0, status, 9, completion, 1, device,
                       endpoint, transfer, len(data)) + data


def pcap(packets, link=249):
    data = struct.pack("<IHHIIII", 0xA1B2C3D4, 2, 4, 0, 0, 262144, link)
    for i, packet in enumerate(packets):
        data += struct.pack("<IIII", 1600000000, i * 1000, len(packet), len(packet)) + packet
    return data


def pcapng(packets, order="<"):
    def block(kind, data):
        data += b"\0" * (-len(data) % 4)
        size = len(data) + 12
        return struct.pack(order + "II", kind, size) + data + struct.pack(order + "I", size)

    data = block(0x0A0D0D0A, struct.pack(order + "IHHq", 0x1A2B3C4D, 1, 0, -1))
    data += block(1, struct.pack(order + "HHIHHB3xI", 249, 0, 262144, 9, 1, 9, 0))
    for i, packet in enumerate(packets):
        data += block(6, struct.pack(order + "5I", 0, 77, i * 1_000_000, len(packet), len(packet)) + packet)
    return data


def series(shots, device):
    events = struct.pack("<II", 8 + len(PRIVATE), 0xC181) + PRIVATE
    event_data = events * shots + struct.pack("<II", 8, 0)
    return [
        usb(ptp(1, 0x9110, 11) + ptp(2, 0x9110, 11, struct.pack("<III", 12, 0xDABC, shots)), 2, device),
        usb(ptp(3, 0x2001, 11), 0x81, device),
        usb(ptp(1, 0x9128, 12, struct.pack("<II", 2, 0)), 2, device),
        usb(ptp(3, 0x2001, 12), 0x81, device),
        usb(ptp(1, 0x9116, 13), 2, device),
        usb(ptp(2, 0x9116, 13, event_data) + ptp(3, 0x2001, 13), 0x81, device),
    ]


class PtpTraceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.a = self.root / "private name.pcap"
        self.b = self.root / "second.pcapng"

    def cli(self, *args):
        return subprocess.run([sys.executable, str(SCRIPT), *args, "--camera", "1:7"],
                              cwd=self.root, text=True, capture_output=True, check=False)

    def test_camera_owned_series_changes_events_not_press_count(self):
        self.a.write_bytes(pcap(series(3, 7)))
        self.b.write_bytes(pcapng(series(5, 9)))
        result = self.cli("compare", self.a, self.b, "--camera-b", "1:9", "--shots", "3", "5")
        self.assertEqual(0, result.returncode, result.stderr)
        report = json.loads(result.stdout)
        self.assertEqual(["0xDABC"], report["shotCountCandidates"])
        self.assertEqual({"a": 1, "b": 1, "delta": 0}, report["counts"]["acceptedShutterRequests"])
        self.assertEqual({"a": 3, "b": 5, "delta": 2}, report["counts"]["event 0xC181 EOS.ObjectAdded"])
        self.assertNotIn("private", result.stdout)

    def test_interleaved_transfers_skip_images_and_hide_identifiers(self):
        tx = 345678901
        command = ptp(1, 0x1009, tx, struct.pack("<I", 123456789))
        image = ptp(2, 0x1009, tx, PRIVATE + ptp(1, 0x100E, 77))
        self.b.write_bytes(pcapng([
            usb(PRIVATE, device=5), usb(PRIVATE, transfer=2),
            usb(command[:5]), usb(ptp(4, 0x4006, tx), 0x83, transfer=1),
            usb(command[5:]), usb(command, completion=1),
            usb(image, 0x81, completion=0), usb(image[:16], 0x81),
            usb(ptp(4, 0x400D, tx), 0x83, transfer=1),
            usb(image[16:] + ptp(3, 0x2001, tx), 0x81),
        ], order=">"))
        result = self.cli("inspect", self.b)
        self.assertEqual(0, result.returncode, result.stderr)
        timeline = json.loads(result.stdout)["timeline"]
        self.assertEqual([
            {"atUs": 0, "command": "0x1009", "data": "in", "durationUs": 7000, "response": "0x2001 OK"},
            {"atUs": 1000, "interrupt": "0x4006"},
            {"atUs": 6000, "interrupt": "0x400D CaptureComplete"},
        ], timeline)
        for value in ("private", str(tx), "123456789", PRIVATE.hex()):
            self.assertNotIn(value, result.stdout)

    def test_half_press_and_busy_are_not_accepted_shutters(self):
        packets = []
        for tx, (press, status) in enumerate([(1, 0x2001), (2, 0x2019), (2, 0x2001), (2, 0x2001)]):
            packets += [usb(ptp(1, 0x9128, tx, struct.pack("<I", press))), usb(ptp(3, status, tx), 0x81)]
        self.a.write_bytes(pcap(packets))
        report = observe(self.a, (1, 7))
        self.assertEqual(2, report.counts["acceptedShutterRequests"])
        self.assertEqual(1, report.counts["response 0x2019 DeviceBusy"])

    def test_only_successful_scalar_writes_are_compared_and_values_stay_local(self):
        def write(value, status):
            return pcap([usb(ptp(1, 0x1016, 1, struct.pack("<I", 0x500F))),
                         usb(ptp(2, 0x1016, 1, struct.pack("<I", value))),
                         usb(ptp(3, status, 1), 0x81)])

        self.a.write_bytes(write(876543210, 0x2001))
        self.b.write_bytes(write(5, 0x2019))
        result = self.cli("inspect", self.a)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("876543210", result.stdout)
        self.assertEqual("0x500F", json.loads(result.stdout)["timeline"][0]["property"])
        self.assertFalse(observe(self.b, (1, 7)).writes)
        comparison = self.cli("compare", self.a, self.b, "--shots", "3", "5")
        self.assertEqual(0, comparison.returncode, comparison.stderr)
        self.assertEqual([], json.loads(comparison.stdout)["shotCountCandidates"])

    def test_invalid_captures_do_not_create_misleading_reports(self):
        command = usb(ptp(1, 0x9116, 1))
        samples = {
            "link type": pcap([command], link=1),
            "selected camera": pcap(series(3, 9)),
            "Truncated": pcapng(series(3, 7))[:-1],
            "Incomplete PTP": pcap([usb(b"\x0c\0")]),
            "Invalid PTP direction": pcap([usb(ptp(1, 0x100E, 1), 0x81)]),
            "Missing final": pcap([command]),
            "Unmatched": pcap([command, usb(ptp(3, 0x2001, 2), 0x81)]),
            "Invalid EOS event": pcap([command, usb(ptp(2, 0x9116, 1, struct.pack("<II", 64, 0xC181)), 0x81)]),
            "Unsuccessful USB": pcap([command, usb(b"", 0x81, status=1)]),
        }
        for message, raw in samples.items():
            with self.subTest(message=message):
                self.a.write_bytes(raw)
                with self.assertRaisesRegex(ValueError, message):
                    observe(self.a, (1, 7))
        out = self.root / "not-created.json"
        result = self.cli("inspect", self.a, "--out", out)
        self.assertNotEqual(0, result.returncode)
        self.assertFalse(out.exists())
        self.assertNotIn("private", result.stderr)

    def test_existing_output_or_input_is_never_replaced(self):
        raw = pcap(series(3, 7))
        self.a.write_bytes(raw)
        result = self.cli("inspect", self.a, "--out", self.a)
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(raw, self.a.read_bytes())


if __name__ == "__main__":
    unittest.main()
