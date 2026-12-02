"""Recreate tiny test-only BMFF controls from Photographer's four-sites CRX fixture."""
from pathlib import Path
from struct import pack

root = Path(__file__).resolve().parents[3]
source = next((root / "canon-cr3-core/src/test/resources").rglob("four-sites.cr3")).read_bytes()
out = root / "canon-cr3-container/src/test/resources/raw-frames"
out.mkdir(parents=True, exist_ok=True)


def box(name, payload):
    return pack(">I4s", 8 + len(payload), name.encode()) + payload


def words(*values):
    return pack(">" + "I" * len(values), *values)


def sample(codes):
    # Project V1 lossless encoder's single opening literal for each 1x1 plane.
    encoded = bytearray(source[255:363])
    for code in codes:
        delta = code - 8192
        residual = 2 * abs(delta) - int(delta < 0)
        encoded.extend(pack(">Q", (128 << 14) | residual))
    return bytes(encoded)


def track(offsets, secondary):
    stsd = source[60:207]
    if secondary:
        sizes = box("stsz", words(0, 140, 1))
        chunks = box("stco", words(0, 1, offsets[2]))
        runs = box("stsc", words(0, 1, 1, 1, 1))
        ticks = box("stts", words(0, 1, 1, 5))
    else:
        sizes = box("stsz", words(0, 0, 3, 140, 140, 140))
        chunks = box("co64", words(0, 2) + pack(">QQ", *offsets[:2]))
        runs = box("stsc", words(0, 2, 1, 2, 1, 2, 1, 1))
        ticks = box("stts", words(0, 2, 2, 5, 1, 7))
    mdhd = box("mdhd", words(0, 0, 0, 1000, 17, 0))
    table = box("stbl", stsd + sizes + runs + chunks + ticks)
    return box("trak", box("mdia", mdhd + box("minf", table)))


def movie(offsets):
    descriptors = box("CCDT", pack(">QII", 0, 0, 1)) + box("CCDT", pack(">QII", 256, 1, 2))
    return box("moov", box("CCTP", bytes(12) + descriptors) + track(offsets, False) + track(offsets, True))


first = len(source[:20]) + len(movie([0, 0, 0])) + 8
primary = [sample([n + d for d in (0, 1, 2, 3)]) for n in (1000, 5000, 11000)]
secondary = sample([3200, 3201, 3202, 3203])
media1 = box("mdat", primary[0] + primary[1] + secondary)
media2 = box("mdat", primary[2])
offsets = [first, first + len(media1), first + 280]
(out / "control.cr3").write_bytes(source[:20] + movie(offsets) + media1 + media2)
