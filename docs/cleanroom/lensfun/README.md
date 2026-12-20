# LF1 · Local optical calibration

Issue [535](https://github.com/carstenartur/Photographer/issues/535) asks whether local XML can supply the existing centered backward RGB map. Compare before the renderer chooses its own valid crop. Use only the public C API of Lensfun 0.3.4 (Debian amd64 0.3.4-1+b3, library SHA-256 `0cde408ebbcaf62e4e39b2bec9e36f23b432f23ac25d7da4a12a452db6293fdc`). No third-party implementation was inspected. The XML is synthetic and contains no copied calibration rows. Its SHA-256 is `215c3c41f8a8b2ecb5348d662ec77cf29227d1f7a3dcdda6fd5f58c1e23527c0`.

Run here with the reference development package installed, or run the last line alone to check the archived observations.

```sh
cc probe.c -llensfun -o /tmp/lf-probe
LC_ALL=C /tmp/lf-probe profile.xml > /tmp/lf-output
diff -u reference.txt /tmp/lf-output
python3 verify.py
```

Each row gives millimetres, target x/y, source x/y for red, green and blue and gain on unit linear input. Fixed 6744 × 4500 pixels, crop factor 1, aspect 3:2, f/4 at 10 m, two knots and three interior focal lengths, five positions from center toward the corner. Use half the pixel-center diagonal for PA and the corresponding 3:2 short radius for PTLens. Interpolate focal-weighted PTLens terms, linear TCA scales and inverse-distance PA weights with exponent 3.5 along the sampled axis.

**SUPPORTED** on this panel. Worst Euclidean error was 0.000654 px per channel and worst relative gain error 0.000009% (limits 0.25 px and 1%). This measures mapping conventions, not optical accuracy. It does not validate multi-knot splines, multidimensional PA interpolation, off-center models or other aspect ratios.
