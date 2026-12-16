# Your first capture in Focus Stack

Start the application with the [quick start](quickstart.md). Open its web address and sign in as `admin` using the password configured for that deployment. The **Dashboard** shows configured camera profiles and recent jobs. You can try the capture workflow with the built-in **Mock** backend before connecting a camera.

For a connected camera, open **Portrait → Use camera · Focus + HDR** to [plan a short focus and exposure sequence](calibrated-portrait.md) from test shots.

Choose **Portrait** to [process an existing portrait series](hyperreal-portrait.md) from your computer or a completed capture job. You can compare and download results without connecting a camera.

## Create a camera profile

1. Choose **Add Camera** on the dashboard.
2. Enter a name such as **Mock studio camera**. Select **Mock** under **Backend Type** and choose **Create**.
3. Open **Cameras**. Look for your profile name and its live view. The mock camera generates a colour pattern and reports simulated battery and exposure values. For a physical camera, follow the [camera setup guide](camera-setup.md) and choose the matching backend.

![A mock camera profile with its generated live view, battery level, model, exposure and focus position](screenshots/mock-camera.webp)

## Capture two frames

1. Open **Jobs**, choose **Create Job**, then select your **Camera Profile**.
2. Select the **Fast** preset, change **Max Frames** to **2** and clear **Enable Motion Detection** for this short mock run. The preset also fills in **Step Size**, **Abort Threshold** and **Quality Mode**. Choose the preset before adjusting individual values.
3. Choose **Create**. Open the job by selecting its ID. The job is initially **CREATED**. Choose **Start** in the detail view.
4. Follow the frame count under **Progress**. Use **Refresh** to request the current state. When the job is **COMPLETED**, choose **Export Frames (ZIP)** to download its individual captures. The **Gallery** also lists completed jobs and offers **Download ZIP** and **Merge Stack**.

![New Job form with a mock camera, the Fast preset, a limit of two frames and motion detection switched off](screenshots/new-job.webp)

## Merge a focus stack

In **Gallery**, choose **Focus fusion** for a completed job with 2–100 frames. This choice affects the merged PNG. It leaves the original files, capture settings and stop advice unchanged.

| Method | When to use it | What to check |
|---|---|---|
| **Pixel · classic** (default) | Start here for a quick comparison. Each pixel comes from the frame with the strongest local response. | Look for grain in smooth areas. |
| **Regional · reduce noise** | Use when frames line up and exposure is consistent. Nearby edges guide the blend. | Check fine lines and edges where the subject meets the background. |
| **Adaptive · align and blend** (experimental) | Use for a stationary subject when changing focus slightly shifts or magnifies the image. Keep the frames in capture order. | Check for double edges from movement, rotation or parallax. |
| **Adaptive · correct clear movement only** (experimental) | Try this when aligning nearly stationary shots causes double edges. | Small shifts and local offsets remain uncorrected. |
| **Adaptive · already aligned** (experimental) | Use if the originals were aligned in advance. | A shift or change in magnification can duplicate edges. |

![Focus fusion selector in the Gallery with Adaptive · align and blend selected](screenshots/focus-fusion.png)

1. Select **Merge Stack** on the job. For RAW files, check whether the gallery reports RAW development or embedded previews. If some captures were unavailable, look for the number of frames used.
2. In **Before / After**, drag the divider. The left side shows the first capture and the right side shows the merge. Move the divider across the same feature and check both fine detail and smooth areas.
3. Choose **Download Merged PNG** to keep the result. Changing methods clears the displayed comparison. Select **Merge Stack** again to try another method. Regional and adaptive filenames end in `-regional.png` and `-adaptive.png`.

![Before / After with a blurred first capture on the left, visible surface detail in the merged image on the right, and the Download Merged PNG button below](screenshots/focus-comparison.png)

### Merge using marked areas

1. On a completed job, click **Choose focus areas**. Mark up to 32 cells on the first frame. The grid follows the image proportions. Use a pointer or navigate with arrow keys and toggle with Space. Include every important depth. Keep the scene stationary and use consistent framing. The server checks the areas before alignment. RAW previews may have different framing from the developed files.
2. For small features at different depths inside the same cell, enable **Check four parts per area**. Each quadrant must have enough focus evidence. This option supports up to eight marked cells of at least 16 × 16 pixels and may keep additional frames or the whole stack.
3. Select **Merge using marked areas**. Photographer reads every original and chooses a small set with strong regional focus peaks. The gallery lists the frames used, counting from one. If a single frame covers all marked details it can supply the entire result. Unclear peaks or an exhausted search budget keep the full stack.
4. Check both marked and unmarked areas. Download the result with the `-sml.png` suffix, then use **Merge Stack** for the full comparison. The first selected frame may change the framing. Fine detail outside marked areas may be lost.

Selection can reduce fusion work. Developing the originals again can also increase total time, especially with RAW. This optional step leaves every original available. See the [API settings](api.md#select-frames-by-focus-area) and [public comparison](focus-public-scenes.md).

### Reading the alignment count

The first readable frame fixes the canvas. In this 65-frame example, Adaptive adjusted 10 of the 64 later frames. All 10 received local corrections only, so no frame was transformed as a whole. A frame counts once even if several areas changed. Subtract the local count from the total to find how many frames were transformed as a whole.

When the entire frame cannot be aligned, Adaptive can match small areas to the first frame in which each has enough detail. Zero adjustments can mean that the stack was already aligned or that there was too little shared detail. The count alone cannot tell you whether the result is sharp.

The screenshots show a test job populated with the [65-frame Canon sample](focus-benchmark.md#reproduce-the-canon-experiment). The two-frame mock job above uses a synthetic pattern. The camera images in the comparison are derived from [Focus Stack Sample by jjjsood](https://huggingface.co/datasets/jjjsood/focus-stack-sample/tree/0f8256edf2d2e3f1f1ea162f78a8bca36eb6915c) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Photographer displays the first preview alongside the developed, aligned and fused RAW frames.

[Canon measurements](focus-benchmark.md#adaptive-fusion-on-the-canon-sweep) · [Fusion parameters and response headers](api.md#analysis)

## Photograph birds at a fixed location

First [configure the external YOLOX-Nano model](developer/operations.md#local-bird-observer) and restart the server. The local bird observer analyses the live view on the application host. When explicitly armed, it requests a full photograph after detecting a qualifying bird. It needs no cloud API key. Use a configured Canon CCAPI or USB profile whose camera supports both live view and capture. A fixed feeder, nest entrance or perch is a useful first setup: choose exposure and focus for that location before starting.

The screenshots below use the built-in **Mock** camera, which generates a static colour pattern without birds. **Duplicate camera frame; waiting for a new image** is expected after the first analysis of this unchanged image. The mock camera demonstrates the controls without producing automatic bird-triggered photographs.

### Preview and select the observation region

1. Open **Observer** and find **Live bird detection**. Select the **Camera**, then choose **Start preview**.
2. Check **Phase: Observing**, **Mode: Preview only** and a decoded camera image. Preview mode analyses frames without taking photographs. A missing model or camera error appears above the controls.
3. Choose **Draw region** and drag over the feeder or perch. Mouse and touch are supported. Alternatively, enter **Left**, **Top**, **Width** and **Height** as fractions of the full frame, from 0 to 1. Choose **Apply settings** to use the edited region.

The detector receives the selected region's actual pixels. The camera still takes a full photograph with its current framing; the region does not crop the saved original. Keep the likely landing position inside the region and leave enough space for the bird to move.

![Bird observer in preview-only mode with a selected region over the mock camera image and zero captures](screenshots/bird-preview.png)

*Preview only. The cyan dashed rectangle marks the selected observation region, covering the central 80% of the image's width and height in this example. The initial region is the full frame.*

### Enable automatic capture

Choose **Arm automatic capture** after checking the preview. **Mode: Automatic capture armed** confirms that a qualifying bird can trigger the camera. The default detector identifies generic birds. For a fixed location, see [local species examples](#local-species-examples).

The initial settings analyse approximately every 500 ms, require a confidence score of 0.5 and a bird area of 0.0025 of the selected region, repeat photographs every five seconds, and reset a visit after three seconds of valid observations without a bird. **Repeat interval (s) = 0** takes one photograph per visit. These are adjustable starting values; the confidence is a model score and the analysis interval is not a measured shutter delay. See [all settings and frame-handling rules](developer/operations.md#local-bird-observer).

![Bird observer armed for automatic capture, with the disarm control visible and no captures from the static mock image](screenshots/bird-armed.png)

*Automatic capture armed. This example sets **Repeat interval (s)** to **0** for one photograph per visit; the initial value is five seconds.*

### Open a photograph and stop observation

After a capture, choose **View observation** beside **Last capture**, or open an event under **Recent Observations**. The detail page shows the preview and **Download original** retrieves the unchanged JPEG or RAW returned by the camera. A preview labelled **Live-view image at trigger** is the frame used for detection; it is distinct from the captured original.

Choose **Disarm automatic capture** to continue watching without photographs. Choose **Stop observer** to finish and release the camera. A photo already triggered may finish saving while the phase reads **Stopping**. Wait for **Stopped** before starting another camera workflow. Closing the browser leaves an armed observer running; an application restart starts it stopped and unarmed, and the current settings are not yet stored as a reusable location profile.

![Stopped bird observer in idle mode, with Start preview available and the last preview and region still visible](screenshots/bird-stopped.png)

*Stopped and idle: **Start preview** is available again. The last analysed frame, observation region and counters remain visible; no further frames are processed.*

Field accuracy, autofocus and timing need a [test with the actual camera](manual-todo.md#local-bird-observer-on-hardware).

## Try an experimental timed capture

Open **HDR Timelapse**, choose **New Session** and select a **Camera Profile**. **Bracket Count** is the number of shots per interval. **EV Step** sets the intended exposure offsets recorded in the shot metadata. The prototype leaves the camera exposure settings as selected on the camera. **Interval (seconds)** and **Total Intervals** control the timing and number of capture intervals. Automatic exposure adjustment, HDR merging and video export are under development.

Choose **Create Session** to review the session and its status. Choose **Start** in the session panel when you are ready to capture. Configuring a session and starting its capture are separate actions. See the [REST API guide](api.md) for programmatic access.

The screenshots were captured in Chromium from the packaged application, using an in-memory database and the project's Java mock camera.

The bird-observer screenshots come from the [successful packaged browser test on `24a6dc3`](https://github.com/carstenartur/Photographer/actions/runs/44620623339). See the [browser test instructions](../frontend-web/e2e/README.md) to reproduce them.

## Suppress doubled edges in the Gallery

Choose **Adaptive · suppress double edges** (API value `ADAPTIVE_GUARDED`) with a sharp first exposure. After normal adaptive alignment, the processor looks horizontally and vertically for two steps of the same polarity separated by 2–5 pixels. It restores the intervening pixels only where the first frame shows a single strong step with matching endpoints. A second check uses the aligned exposure with the strongest horizontal gradients in each 16-pixel row segment. It interpolates an isolated bright peak from its two neighbours when the source shows a flat background there and the stronger adjacent edge matches. This can help on narrow upright lettering even when the first exposure is blurred. The server log reports the total number corrected. Compare with **Adaptive** on fine repeated texture. A blurred first frame, larger displacements and motion without a matching reference edge can leave artifacts.

## Reduce burst noise

Choose **Series → Reduce burst noise**. Upload 2–48 equal-size CR3 files or 16-bit sRGB PNGs without alpha, or choose a completed job. Keep illumination, exposure, framing and focus fixed. The first frame defines the canvas. The estimator searches green-channel translations up to four pixels per axis. It ignores observations differing from the first by more than 3072/65535 on any channel. The PNG stores the rounded sRGB mean at 16 bits per channel. This operates after development, so small movement may still soften detail. Rotation and zoom are unsupported.

Send a multipart POST to `/api/v1/analysis/series` with repeated `frames` or one `jobId`. The usual upload and decode limits apply. Use a stored job for large bursts.

## Local species examples

For a fixed perch, point the server environment variable `PHOTOGRAPHER_BIRD_EXAMPLES` at a directory with 2–64 species folders, for example `Amsel/` and `Eisvogel/`. Place 2–32 tightly cropped JPEG or PNG examples per species in each. Include different poses, lighting and likely confusers. Restart the server. In **Observer → Live bird detection**, type the exact folder name into **Species filter** and start preview. Leave the field empty to detect any bird.

After YOLOX locates a bird, the local filter compares colour histograms from four regions to the two closest examples per class. It drops small crops, distant matches and ambiguous results before the capture decision. Confidence still describes bird detection. Folder labels and example images stay local. No species weights or examples ship with this feature. Similar plumage, shadows or background can cause mistakes. Check preview before arming. The generated test checks filtering logic only.

## Depth and refocusing

Use **Series** with 2–48 equal-size frames of a stationary subject in focus order. Check filenames with the **Refocus** slider. In the same multipart request, select `mode=DEPTH`, `CONFIDENCE` or `REFOCUS` with a one-based `plane`. The default mode is `BURST`. The existing conservative registration estimates translation and focus breathing relative to the first frame; it does not compensate moving subjects or parallax.

- **Relative depth map** estimates a plane at each pixel using several spatial scales. Optional colour-aware smoothing can be enabled in the server configuration. The map encodes relative positions from 1 (first) to 255 (last), with black for weak or ambiguous evidence. These are relative positions, independent of physical distance. The map exports as an 8-bit PNG.
- **Focus confidence** shows the gap between the original top two focus scores divided by the best score. Values below 10% have no displayed depth. This is a focus-evidence diagnostic, not a probability that the smoothed depth is correct. The map exports as an 8-bit PNG.
- **Refocus** applies increasing Gaussian blur to confident regions away from the selected plane. Samples from distinct estimated depth surfaces do not exchange colour; the blur averages linear light. Uncertain regions keep their winning samples. The photograph exports as a **16-bit sRGB PNG**, preserving RGB16 source detail through development, registration and rendering. JPEG/RGB8 inputs remain limited by their original precision.

Use CR3, RGB8 photographs or RGB16 sRGB files without alpha. Other high-precision colour models are rejected rather than silently reduced to RGB8. The refocus effect uses relative frame spacing, so it cannot reproduce a calibrated aperture, hidden background or foreground occlusion. Wrong depth, motion and parallax can still cause artifacts. See the [algorithm, public comparison and reproduction commands](focus-depth-refocus.md).
