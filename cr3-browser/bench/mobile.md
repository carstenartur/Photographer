# HTTP gallery benchmark

Run from the built cr3-browser directory with Python Playwright, Chromium and WebKit installed.

```sh
python3 bench/mobile.py
python3 bench/mobile.py --full
```

The first command launches a fresh browser for each preset and file, three times.
The second develops a single full-size frame per combination. The HTTP server accepts
byte ranges for the two original files and disables caching. The viewer reports cumulative
CR3 bytes and time through the second animation frame after each draw. Thumbnail and
JPEG times start at visibility. RAW times start when development is requested.
The sampled RSS is for the largest matching renderer process and includes its baseline.
Close other browsers before measuring. GPU and network processes are separate.
Short peaks between samples may be missed. These are Linux host measurements with
mobile viewport and input emulation over loopback. They cannot establish physical
device memory limits or cellular network timings.

## Preview medians

| Preset | Image | Thumbnail ms | JPEG ms | RAW ms | JPEG / RAW renderer MiB |
|---|---|---:|---:|---:|---:|
| Chromium 158, Pixel 7 | G5 X II | 55 | 110 | 1177 | 119.8 / 242.3 |
| Chromium 158, Pixel 7 | EOS R | 47 | 135 | 1559 | 114.0 / 259.3 |
| WebKit 26.5, iPhone 15 | G5 X II | 162 | 297 | 2406 | 274.6 / 451.1 |
| WebKit 26.5, iPhone 15 | EOS R | 342 | 509 | 4025 | 270.5 / 528.7 |
| WebKit 26.5, iPad Pro 11 | G5 X II | 233 | 378 | 2828 | 299.2 / 496.4 |
| WebKit 26.5, iPad Pro 11 | EOS R | 317 | 440 | 3458 | 299.0 / 564.6 |

Both thumbnails required 24,576 bytes. The larger camera JPEG was visible after
189,579 of 22,920,507 bytes for the G5 X II and 260,891 of 40,282,915 bytes for
the EOS R. Both RAW modes used the complete file without overlapping ranges.
The first measurement used the alpha.4 viewer at f55d621 and the original process
sampler. Subsequent changes to the harness isolate simulator PIDs and add full-size runs.
