"""Compare the proposed centered mapping to independent Lensfun observations."""
import math
from pathlib import Path

pixels = gain = 0
for row in Path(__file__).with_name("reference.txt").read_text().splitlines():
    f, x, y, *expected, v = map(float, row.split())
    x -= 3371.5
    y -= 2249.5
    t = (f - 24) / 24
    r = math.hypot(x, y) / math.hypot(3371.5, 2249.5)
    u = r * math.sqrt(3.25)
    a, b, c = [(lo*24*(1-t) + hi*48*t)/f for lo, hi in
               [(0.001, 0.002), (-0.02, -0.01), (0.003, 0.004)]]
    scale = 1 + a*(u**3-1) + b*(u**2-1) + c*(u-1)
    shift = 0.0003 + 0.0002*t
    for i, k in enumerate([1+shift, 1, 1-shift]):
        pixels = max(pixels, math.hypot(3371.5+x*scale*k-expected[2*i],
                                        2249.5+y*scale*k-expected[2*i+1]))
    w = t**3.5 / (t**3.5 + (1-t)**3.5)
    value = 1 / (1 + (-0.4+0.2*w)*r**2 + (0.15-0.1*w)*r**4 + (-0.03+0.02*w)*r**6)
    gain = max(gain, abs(value/v-1))
print(f"max mapping distance {pixels:.6f} px, max gain error {gain:.6%}")
assert pixels <= 0.25 and gain <= 0.01
