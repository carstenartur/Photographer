#!/usr/bin/env python3
"""Inspect or compare offline Canon PTP recordings without exporting payloads."""

from __future__ import annotations

import argparse
from collections import Counter, defaultdict
from dataclasses import dataclass
import json
from pathlib import Path
import struct
from typing import Iterator, NamedTuple

from usbpcap import Transfer, transfers


HEADER = struct.Struct("<IHHI")
COMMAND, DATA, RESPONSE, EVENT = 1, 2, 3, 4
CODE_FAMILIES = {COMMAND: (1, 9), DATA: (1, 9), RESPONSE: (2, 10), EVENT: (4, 12)}
INITIATE_CAPTURE, SET_PROPERTY, OK = 0x100E, 0x1016, 0x2001
EOS_SET_PROPERTY, EOS_GET_EVENT, EOS_RELEASE_ON = 0x9110, 0x9116, 0x9128
NAMES = {
    INITIATE_CAPTURE: "InitiateCapture", SET_PROPERTY: "SetDevicePropValue",
    OK: "OK", 0x2019: "DeviceBusy", 0x4002: "ObjectAdded", 0x400D: "CaptureComplete",
    EOS_SET_PROPERTY: "EOS.SetDeviceProp", EOS_GET_EVENT: "EOS.GetEvent",
    EOS_RELEASE_ON: "EOS.RemoteReleaseOn", 0x9129: "EOS.RemoteReleaseOff",
    0x9153: "EOS.GetLiveViewData", 0x9155: "EOS.FocusDrive",
    0xC181: "EOS.ObjectAdded", 0xC189: "EOS.PropertyChanged", 0xC1A7: "EOS.ObjectInfoEx",
}


def label(code: int) -> str:
    return f"0x{code:04X} {NAMES.get(code, '')}".rstrip()


class Container(NamedTuple):
    time_us: int
    kind: int
    code: int
    transaction: int
    inbound: bool
    body: bytes


class Endpoint:
    """Reassemble split headers and skip image data by length, never by searching for headers."""

    def __init__(self):
        self.buffer = bytearray()
        self.remaining = 0
        self.keep = False
        self.started = 0

    def _start_body(self, inbound: bool, interrupt: bool) -> None:
        length, kind, code, _ = HEADER.unpack(self.buffer)
        if (length < HEADER.size or length == 0xFFFFFFFF or (kind == EVENT) != interrupt
                or code >> 12 not in CODE_FAMILIES.get(kind, ())):
            raise ValueError("Invalid PTP header; check the camera address and capture boundaries")
        self.remaining = length - HEADER.size
        if kind != DATA:
            max_params = 3 if kind == EVENT else 5
            if inbound != (kind in (RESPONSE, EVENT)) or self.remaining > max_params * 4 or self.remaining % 4:
                raise ValueError("Invalid PTP direction or parameter length")
            self.keep = kind == COMMAND and code in (EOS_RELEASE_ON, SET_PROPERTY)
        elif code == EOS_GET_EVENT:
            if not inbound or self.remaining > 1024 * 1024:
                raise ValueError("Invalid direction or oversized EOS event list")
            self.keep = True
        elif code in (SET_PROPERTY, EOS_SET_PROPERTY):
            if inbound:
                raise ValueError("Invalid direction for PTP property write")
            self.keep = self.remaining <= 12
        else:
            self.keep = False

    def feed(self, transfer: Transfer) -> Iterator[Container]:
        inbound = bool(transfer.endpoint & 0x80)
        data = transfer.data
        while data:
            if not self.buffer:
                self.started = transfer.time_us
            if len(self.buffer) < HEADER.size:
                take = min(HEADER.size - len(self.buffer), len(data))
                self.buffer.extend(data[:take])
                data = data[take:]
                if len(self.buffer) < HEADER.size:
                    return
                self._start_body(inbound, transfer.interrupt)
            take = min(self.remaining, len(data))
            if self.keep:
                self.buffer.extend(data[:take])
            self.remaining -= take
            data = data[take:]
            if not self.remaining:
                _, kind, code, transaction = HEADER.unpack_from(self.buffer)
                yield Container(self.started, kind, code, transaction, inbound, bytes(self.buffer[HEADER.size:]))
                self.buffer.clear()


def containers(path: Path, camera: tuple[int, int]) -> Iterator[Container]:
    streams = defaultdict(Endpoint)
    for transfer in transfers(path, camera):
        yield from streams[transfer.endpoint].feed(transfer)
    if any(stream.buffer for stream in streams.values()):
        raise ValueError("Incomplete PTP container at the end of the recording")


def eos_events(data: bytes) -> Iterator[int]:
    cursor = 0
    while cursor < len(data):
        if len(data) - cursor < 8:
            raise ValueError("Truncated EOS event header")
        size, code = struct.unpack_from("<II", data, cursor)
        if code == 0 and size in (0, 8) and cursor + 8 == len(data):
            return
        if size < 8 or size > len(data) - cursor or code >> 12 not in (4, 12):
            raise ValueError("Invalid EOS event entry")
        yield code
        cursor += size


def scalar_write(command: Container, data: Container) -> tuple[str, int] | None:
    if command.code == EOS_SET_PROPERTY and len(data.body) == 12:
        size, prop, value = struct.unpack("<III", data.body)
        if size != 12:
            return None
    elif command.code == SET_PROPERTY and len(command.body) == 4 and len(data.body) in (1, 2, 4):
        prop, = struct.unpack("<I", command.body)
        value = int.from_bytes(data.body, "little")
    else:
        return None
    if prop >> 12 in (5, 13):
        return f"0x{prop:04X}", value
    return None


@dataclass
class Observation:
    counts: Counter[str]
    timeline: list[dict]
    # Only for equality comparisons in memory. Never serialize the observation itself.
    writes: dict[str, list[int]]


def observe(path: Path, camera: tuple[int, int]) -> Observation:
    counts = Counter(acceptedShutterRequests=0)
    timeline = []
    writes = defaultdict(list)
    pending = None
    for item in containers(path, camera):
        if item.kind in (COMMAND, EVENT) and len(timeline) >= 100_000:
            raise ValueError("Recording too long; use a shorter experiment")
        if item.kind == EVENT:
            name = label(item.code)
            counts["event " + name] += 1
            timeline.append({"atUs": item.time_us, "interrupt": name})
        elif item.kind == COMMAND:
            if pending is not None:
                raise ValueError("New PTP command before the previous response")
            pending = item
            write = None
            name = label(item.code)
            shutter = item.code == INITIATE_CAPTURE
            if item.code == EOS_RELEASE_ON:
                press = int.from_bytes(item.body[:4], "little")
                name += {1: "/half", 2: "/full"}.get(press, "/other")
                shutter = press == 2
            counts["command " + name] += 1
            row = {"atUs": item.time_us, "command": name}
            timeline.append(row)
        elif pending is None or pending.transaction != item.transaction:
            raise ValueError("Unmatched PTP transaction; record complete commands and responses")
        elif item.kind == DATA:
            if item.code != pending.code or "data" in row:
                raise ValueError("Unexpected PTP data phase")
            row["data"] = "in" if item.inbound else "out"
            write = scalar_write(pending, item)
            if write:
                row["property"] = write[0]
            if item.code == EOS_GET_EVENT:
                events = Counter(label(code) for code in eos_events(item.body))
                row["events"] = events
                for name, number in events.items():
                    counts["event " + name] += number
        else:
            response = label(item.code)
            counts["response " + response] += 1
            row.update(response=response, durationUs=item.time_us - row["atUs"])
            if item.code == OK:
                if shutter:
                    counts["acceptedShutterRequests"] += 1
                if write:
                    writes[write[0]].append(write[1])
            pending = None
    if pending is not None:
        raise ValueError("Missing final PTP response")
    if not any("command" in row for row in timeline):
        raise ValueError("No complete PTP transactions for the selected camera")
    # An interrupt can finish before a command split across two USB transfers.
    timeline.sort(key=lambda entry: entry["atUs"])
    first = timeline[0]["atUs"]
    for entry in timeline:
        entry["atUs"] -= first
    return Observation(counts, timeline, writes)


def compare(a: Observation, b: Observation, shots: list[int] | None) -> dict:
    counts = {}
    for name in sorted(a.counts.keys() | b.counts.keys()):
        counts[name] = {"a": a.counts[name], "b": b.counts[name], "delta": b.counts[name] - a.counts[name]}
    changed = sorted(key for key in a.writes.keys() | b.writes.keys()
                     if a.writes.get(key) != b.writes.get(key))
    result = {"counts": counts, "changedScalarWrites": changed}
    if shots:
        result["shotCountCandidates"] = [key for key in changed
                                         if a.writes.get(key) == [shots[0]] and b.writes.get(key) == [shots[1]]]
    return result


def address(value: str) -> tuple[int, int]:
    try:
        bus, device = map(int, value.split(":"))
    except ValueError:
        raise argparse.ArgumentTypeError("Expected a decimal USB bus:device address") from None
    if not (0 <= bus <= 65535 and 1 <= device <= 127):
        raise argparse.ArgumentTypeError("USB bus or device address out of range")
    return bus, device


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    inspect = commands.add_parser("inspect", help="redacted timeline of one recording")
    diff = commands.add_parser("compare", help="compare two recordings, B minus A")
    for command in (inspect, diff):
        command.add_argument("a", type=Path, help="USBPcap PCAP or PCAPNG file")
        command.add_argument("--camera", required=True, type=address, metavar="BUS:DEVICE")
        command.add_argument("--out", type=Path, help="write a new UTF-8 JSON file instead of stdout")
    diff.add_argument("b", type=Path)
    diff.add_argument("--camera-b", type=address, metavar="BUS:DEVICE", help="if the address changed")
    diff.add_argument("--shots", nargs=2, type=int, metavar=("A", "B"), help="distinct shot counts selected in EOS Utility")
    args = parser.parse_args()
    try:
        if args.command == "inspect":
            a = observe(args.a, args.camera)
            report = {"counts": a.counts, "timeline": a.timeline}
        else:
            if args.shots and (min(args.shots) < 1 or max(args.shots) > 1000 or args.shots[0] == args.shots[1]):
                parser.error("--shots requires two distinct counts in 1..1000")
            report = compare(observe(args.a, args.camera), observe(args.b, args.camera_b or args.camera), args.shots)
        text = json.dumps({"schema": "canon-ptp-" + args.command + "-v1", **report}, indent=2, sort_keys=True)
        if args.out:
            with args.out.open("x", encoding="utf-8") as output:
                output.write(text + "\n")
        else:
            print(text)
    except OSError as error:
        parser.exit(1, f"Capture or report I/O error: {error.strerror}\n")
    except ValueError as error:
        parser.exit(1, f"PTP observation failed: {error}\n")


if __name__ == "__main__":
    main()
