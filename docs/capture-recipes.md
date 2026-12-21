# Local capture recipes

Capture recipes combine relative exposure compensation, relative lens focus movement, settling time, repeats and a minimum interval. They run on the local backend under one physical camera lease. Local application authentication is required; a Canon account is not part of this workflow.

[Calibrated portrait capture](calibrated-portrait.md) uses the same lease, run history and original storage for test exposures and a separate, optimized final series.

## Use

Open **Capture recipes**, choose a camera profile and check its capabilities. Compose one or more steps, save the recipe, then start it explicitly. Saving does not release the shutter. Close live preview and deactivate OBS sources before starting. Focus-stack, astro and local bird-trigger workflows remain available in their existing pages.

EV offsets are relative to the camera's initial exposure compensation. For example, steps `-1, 0, +1`, two repeats and a `+1` EV ramp request offsets `-1, 0, +1`, then `0, +1, +2`. Every target must be in the camera-advertised set before execution moves the lens or takes a picture. Values are not rounded to the nearest supported setting.

After checking capabilities, the EV input offers exact supported offsets. Use these suggestions for fractional stops; a shortened decimal such as `0.333` does not represent the camera's exact one-third-stop setting.

The production CCAPI provider requires one exact advertised exposure endpoint with both GET and PUT, and an advertised readable mode endpoint reporting P, Av or Tv. It preserves Canon's advertised wire value, including fractional stops, and reads back the resulting compensation before capture. Other modes and USB compensation are currently unavailable in this provider; zero-offset recipes can still use their normal capture/focus functionality. The mock camera implements observable simulated exposure for repeatable software tests. No physical camera/firmware combination has been newly qualified by these tests.

Focus steps are relative near/far commands with magnitude 1–3. They are not calibrated distances. The final focus position is retained. The repeat interval is a minimum start-to-start interval; a slow capture is completed without skipped steps. A settling delay follows setting changes. A run is bounded to 1,000 captures and six hours, with cancellation checked between camera operations and during waits.

Exposure restoration is attempted and read back on completion, error or cancellation. If the camera disconnects or rejects restoration, the run reports `EXPOSURE_RESTORE_FAILED`; inspect the camera's setting before continuing. Cancellation does not steal a lease from an in-flight camera operation. The lease is released after camera cleanup finishes.

## Originals and restart

Successful captures are immediately retained in the existing frame store, with byte length and SHA-256 in the run record. **Download original** returns those bytes; it does not develop a RAW file or substitute a JPEG preview. RAW preference is used when the backend offers it, subject to the camera's configured recording format. Empty or unavailable transfers fail explicitly. A capture is limited to 128 MiB and a run to 4 GiB of retained bytes.

Definitions and run history are durable under `focusstack.recipes.root` (default `./data/recipes`); captured bytes use `focusstack.storage.images-dir`. Keep both directories. One process exclusively owns the recipe directory. After an unexpected restart, a running record becomes `INTERRUPTED` and is never resumed automatically: repeating a shutter release could create an unwanted extra exposure. Previously retained frames remain downloadable without a connected camera. Up to 1,000 definitions and 1,000 run records are retained; the history response shows the latest 100 runs and retrieves frame details on demand.

A pending-frame journal bridges the separate original and run-manifest writes. Restart keeps a frame already referenced by its run and removes an unpublished frame left by an interrupted write. Existing committed captures are preserved. **Inspect RAW frames** opens the selected retained CR3 in the [RAW browser](cr3/frame-workflows.md).

The existing HDR timelapse capture path now uses the same acknowledged EV transaction and stores returned camera bytes. Its HDR fusion and video processors are still deployment-dependent prototypes; a mock processor does not create a purported HDR result. Prefer Capture recipes for saved, owner-scoped sequences and original downloads.

HDR merging is an explicit processor capability. A processor without it does not reread the saved originals. An available processor must fit its combined input into the 256 MiB merge-input limit.

## Local API triggers

All paths below require the local user's authentication. A saved recipe can be triggered by another local application without automating the browser. Neither credentials nor camera URLs belong in a recipe URL.

| Method and path below `/api/v1/capture-recipes` | Action |
| --- | --- |
| `GET /`, `POST /`, `DELETE /{id}` | List, save or remove the current user's recipe definition |
| `GET /capabilities/{cameraId}` | Query currently usable exposure/focus operations under camera ownership |
| `POST /{id}/runs` with `{"cameraId":"…"}` | Start a bounded run |
| `GET /runs`, `GET /runs/{id}` | List recent history or inspect a run and its frames |
| `POST /runs/{id}/cancel` | Request cooperative cancellation |
| `GET /runs/{id}/frames/{frameId}/original` | Download an owner-scoped retained original |

Run `mvn -B test -pl app -am -Dtest=ExposureBracketTest,RecipeCaptureServiceTest,CanonCcapiExposureClientTest,CaptureRecipeServiceTest,CaptureRecipeControllerTest -Dsurefire.failIfNoSpecifiedTests=false` for focused software coverage. These tests complement the [canonical product verification](developer/contributing.md).

## External camera agent

Run Photographer on the host connected to the camera. The Python 3.9+ client uses
the existing capture recipe API. It does not install software on the camera or
change its firmware. Save the following recipe as `sweep.json`.

```json
{"operation":"focus-stack","frames":3,"focusStep":-2,"settleTimeMs":50}
```

```bash
python3 scripts/camera_agent.py simulate sweep.json
```

The offline preview shows the earliest shutter times, excluding lens movement,
exposure and transfer time. The host moves focus **before every frame**, including
the first. Use -3 to -1 for near or 1 to 3 for far, 2–1000 frames and 0–10000 ms
settling time. Steps are relative, not physical distances. Set exposure on the
camera. The agent does not restore focus or accept exposure overrides.

`capabilities` queries the selected profile without moving focus or releasing
the shutter. `focus: true` indicates relative focus control through Photographer,
not support for running code on the camera. **`start` triggers real captures**
and checks for this capability before saving a recipe.
Replace the example origin, username and camera profile ID. The client prompts
for the password. HTTP is allowed only on `127.0.0.1` or `[::1]`.

```bash
server=https://photographer.example
python3 scripts/camera_agent.py capabilities --server "$server" --user alice --camera cam
python3 scripts/camera_agent.py start sweep.json --server "$server" --user alice --camera cam
python3 scripts/camera_agent.py status RUN_UUID --server "$server" --user alice
python3 scripts/camera_agent.py cancel RUN_UUID --server "$server" --user alice
```

Use the returned run `id` for `RUN_UUID`. Each start
saves a recipe and submits one asynchronous run. The host must stay running
and connected to the camera, but the client can disconnect. Check run history
before retrying a lost response to avoid duplicate captures. Cancellation is
cooperative. Check status again to confirm.
