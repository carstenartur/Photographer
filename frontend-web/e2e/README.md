# Packaged browser smoke test

Run from the repository root on a machine with Docker BuildKit, Python 3.10 or later, and enough space for the product image and a Chromium installation.

```sh
export PHOTOGRAPHER_BIRD_MODEL="$HOME/.local/share/photographer/yolox_nano.onnx"
bash scripts/fetch_bird_model.sh "$PHOTOGRAPHER_BIRD_MODEL"
python3 -m venv target/browser-venv
target/browser-venv/bin/pip install -r frontend-web/e2e/requirements.txt
target/browser-venv/bin/python -m playwright install --with-deps chromium
target/browser-venv/bin/python frontend-web/e2e/smoke.py
```

The first run downloads build dependencies, the base images and the pinned browser. The script builds the product with its Dockerfile, starts Spring Boot and its Vite bundle on a random loopback port, and runs against an in-memory H2 database with a mock camera. It generates an admin password for each run and removes the container and disposable image on exit. The scenarios cover sign-in, profile creation/editing/deletion, a two-frame capture and ZIP export, session creation, Fresnel pairing/revocation, local bird preview and its explicit arm/disarm/stop lifecycle, a job bookmark, a backend error and a phone viewport. The test changes only the disposable instance.

CI reuses the Docker smoke image by passing `--image focusstack:test`. A failed run writes a screenshot, Playwright trace and application log in `target/browser-smoke/`. The trace can contain the generated credentials for the disposable test instance. Open the trace with `target/browser-venv/bin/python -m playwright show-trace target/browser-smoke/trace.zip`. Pass `--captures target/browser-guide` to refresh the source screenshots for the user guide. The ordinary unit suite continues to run through `npm test` in `frontend-web`.

## Packaged local application

After packaging the frontend and application with Maven, the same scenarios can run without Docker:

```sh
target/browser-venv/bin/python frontend-web/e2e/smoke.py \
  --jar app/target/focusstack.jar --captures target/browser-guide
```

Use `--java /path/to/java` and `--chromium /path/to/chromium` to select installed executables. Java must support the packaged application's Java 25 classes. This mode starts a separate Java process with the persistent `local` profile and a temporary data root, from a different working directory. It restarts the process and verifies that camera profiles, completed recipe history and original bytes survive. The temporary instance and its credentials are removed after the test.

Browser HTTP and WebSocket routes are restricted to the exact test application's origin in every context, including the independent OBS session. Chromium background networking, component updates and sync are disabled; a closed loopback proxy denies non-loopback egress outside page routes. No external browser request is required by the scenarios. A page request to another origin fails acceptance. This browser restriction does not replace the application's own offline inference and telemetry settings.

Both modes exercise guided preview geometry, an independently authenticated two-camera OBS source, the capture conflict while OBS owns the camera, and lease release when the sources close. A recipe is saved and run through the real UI with three acknowledged mock exposures, three distinct originals, verified download hashes and restoration to the starting exposure. Desktop and phone layouts are checked.

Local mode additionally serves the existing tiny `raw-frames/control.cr3` fixture through a loopback CCAPI test camera. The application's normal discovery, card listing, range transfer, original verification and RAW APIs are exercised without intercepting browser responses. It verifies byte-identical original download, primary frame selection, exact encoded sample export, a TIFF range ZIP and independent secondary-track selection. The fixture is constructed test data; this does not qualify camera RAW Burst or Dual Pixel hardware behavior.

## Bird observer screenshots and assertions

The bird scenario uses the packaged React interface, Spring Boot endpoints, externally configured local bird detector, and built-in mock camera. It does not intercept or replace API responses, inject detection boxes, or edit the rendered interface. No hardware camera is contacted.

It starts in **Preview only**, waits for a decoded image and a completed local inference, draws the observation region with pointer input, refines its coordinates, and checks the applied region through the authenticated backend. It then restarts preview to analyse that crop. After further frames, it checks that preview has created neither captures nor observation events. It explicitly arms and disarms automatic capture, stops the observer, and checks a subsequent UI status poll to confirm that the worker counters remain stopped.

The mock camera supplies a synthetic color gradient, not a bird photograph. Its unchanged frame bytes intentionally exercise duplicate-frame rejection. The **Duplicate camera frame; waiting for a new image** message is expected; the test does not hide it. There are no bird boxes or capture events in this scenario, and arming leaves the capture count at zero. These screenshots demonstrate the controls and lifecycle, not successful bird recognition, a hardware capture, or field performance. A real bird-image detection test and a connected-camera acceptance run are separate evidence.

With `--captures`, the scenario writes the following unmodified application-panel screenshots:

| File | Verified state |
| --- | --- |
| `bird-preview.png` | Preview-only mode, selected observation region, analysed mock frame, zero captures. |
| `bird-armed.png` | Automatic capture explicitly armed; repeated mock frames do not trigger a photo. |
| `bird-stopped.png` | Observer stopped and disarmed; counters remain unchanged on the next status poll. |

The test requires the separately supplied model to initialize at runtime. Missing models or incompatible native inference libraries fail the scenario instead of producing a placeholder screenshot.
