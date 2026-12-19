"""Read one explicitly selected USB device from a local USBPcap recording."""

from __future__ import annotations

import struct
from pathlib import Path
from typing import BinaryIO, Iterator, NamedTuple


USBPCAP = 249
USB_HEADER = struct.Struct("<H8xI2xBHHBBI")
INTERRUPT, BULK = 1, 3  # USBPcap transfer types, not USB endpoint attributes
MAX_RECORD = 16 * 1024 * 1024
SECTION = b"\x0a\x0d\x0d\x0a"
PCAP_MAGIC = {
    b"\xd4\xc3\xb2\xa1": ("<", 1),
    b"\xa1\xb2\xc3\xd4": (">", 1),
    b"\x4d\x3c\xb2\xa1": ("<", 1000),
    b"\xa1\xb2\x3c\x4d": (">", 1000),
}


class Transfer(NamedTuple):
    time_us: int
    endpoint: int
    interrupt: bool
    data: memoryview


def _read(stream: BinaryIO, size: int) -> bytes:
    if not 0 <= size <= MAX_RECORD:
        raise ValueError("Invalid or oversized capture record")
    data = stream.read(size)
    if len(data) != size:
        raise ValueError("Truncated capture file")
    return data


def _pcap(stream: BinaryIO, order: str, divisor: int) -> Iterator[tuple[int, memoryview]]:
    major, minor, snaplen, link = struct.unpack(order + "HH8xII", _read(stream, 20))
    if (major, minor, link) != (2, 4, USBPCAP):
        raise ValueError("Expected a USBPcap (link type 249) PCAP 2.4 file")
    while header := stream.read(16):
        if len(header) != 16:
            raise ValueError("Truncated PCAP record header")
        seconds, fraction, captured, original = struct.unpack(order + "IIII", header)
        if captured != original or captured > snaplen:
            raise ValueError("Incomplete PCAP packet; record without a snapshot limit")
        yield seconds * 1_000_000 + fraction // divisor, memoryview(_read(stream, captured))


def _ticks_per_second(options: memoryview, order: str) -> int:
    ticks = 1_000_000
    while options:
        if len(options) < 4:
            raise ValueError("Truncated interface option")
        code, size = struct.unpack_from(order + "HH", options)
        end = 4 + ((size + 3) & ~3)
        if end > len(options):
            raise ValueError("Invalid interface option length")
        if code == 0:
            break
        if code == 9:  # if_tsresol
            if size != 1:
                raise ValueError("Invalid timestamp resolution")
            value = options[4]
            ticks = (2 if value & 128 else 10) ** (value & 127)
        options = options[end:]
    return ticks


def _pcapng(stream: BinaryIO) -> Iterator[tuple[int, memoryview]]:
    section = _read(stream, 8)
    order = {b"\x4d\x3c\x2b\x1a": "<", b"\x1a\x2b\x3c\x4d": ">"}.get(section[4:])
    if not order:
        raise ValueError("Invalid PCAPNG byte order")
    size, = struct.unpack_from(order + "I", section)
    if size < 28 or size % 4:
        raise ValueError("Invalid PCAPNG section size")
    rest = _read(stream, size - 12)
    if struct.unpack_from(order + "HH", rest) != (1, 0) or rest[-4:] != section[:4]:
        raise ValueError("Expected a complete PCAPNG 1.0 section header")

    ticks = None
    while header := stream.read(8):
        if len(header) != 8:
            raise ValueError("Truncated PCAPNG block header")
        kind, size = struct.unpack(order + "II", header)
        if size < 12 or size % 4:
            raise ValueError("Invalid PCAPNG block size")
        block = _read(stream, size - 8)
        if block[-4:] != header[4:]:
            raise ValueError("Mismatched PCAPNG block lengths")
        body = memoryview(block)[:-4]
        if header[:4] == SECTION or (kind == 1 and ticks is not None):
            raise ValueError("Export one USBPcap interface in a single PCAPNG section")
        if kind == 1:
            if len(body) < 8 or struct.unpack_from(order + "H", body)[0] != USBPCAP:
                raise ValueError("Expected a USBPcap interface (link type 249)")
            ticks = _ticks_per_second(body[8:], order)
        elif kind == 6:  # Enhanced Packet Block
            if ticks is None or len(body) < 20:
                raise ValueError("Invalid PCAPNG packet or missing interface")
            interface, high, low, captured, original = struct.unpack_from(order + "5I", body)
            if interface != 0 or captured != original or captured > len(body) - 20:
                raise ValueError("Invalid interface or incomplete PCAPNG packet")
            yield ((high << 32) | low) * 1_000_000 // ticks, body[20:20 + captured]
        elif kind in (2, 3):
            raise ValueError("Only Enhanced Packet Blocks are supported in PCAPNG")


def transfers(path: Path, camera: tuple[int, int]) -> Iterator[Transfer]:
    with path.open("rb") as stream:
        magic = _read(stream, 4)
        if magic == SECTION:
            packets = _pcapng(stream)
        elif magic in PCAP_MAGIC:
            packets = _pcap(stream, *PCAP_MAGIC[magic])
        else:
            raise ValueError("Expected an uncompressed USBPcap PCAP or PCAPNG recording")

        for time_us, packet in packets:
            if len(packet) < USB_HEADER.size:
                raise ValueError("Truncated USBPcap header")
            size, status, info, bus, device, endpoint, kind, length = USB_HEADER.unpack_from(packet)
            if (bus, device) != camera or kind not in (BULK, INTERRUPT):
                continue
            # OUT bytes are in the submission; IN bytes are in the completion.
            completion = bool(info & 1)
            if completion and status:
                raise ValueError("Unsuccessful USB transfer on selected device")
            if completion != bool(endpoint & 0x80) or not length:
                continue
            if size < USB_HEADER.size or size + length != len(packet):
                raise ValueError("Inconsistent USBPcap transfer length")
            yield Transfer(time_us, endpoint, kind == INTERRUPT, packet[size:])
