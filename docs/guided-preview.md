# Camera live view and OBS

Open **Cameras**, then **Live view** for a configured camera. The page starts a preview when visible. **Stop preview**, leaving the page or hiding the tab releases that viewer. Other viewers can keep the camera active. If a browser disappears without detaching, its last poll expires after five seconds, checked once per second. A blocked transport must finish its cleanup before another operation can own the camera.

## Framing

Select a crop aspect, thirds or center grid, portrait eye line and safe margin. The eye line and safe area use the selected crop. A local JPEG, PNG or WebP up to 20 MiB can overlay the image with adjustable opacity. Save a named display preset to keep its settings in this browser for this profile. The reference file stays in the tab and must be selected again after reopening. Captures and originals retain their camera framing.

The resolution comes from the decoded preview image. Delivered frames/s measures distinct received sequences presented by this browser over the last three seconds. Camera previews can repeat the same scene content. Camera, network, browser visibility and OBS scene activity all affect delivery.

## OBS Browser Source

1. From the guided view, copy the address of **Open OBS source**, for example `http://127.0.0.1:8080/obs?camera=studio`. Use the same host and port throughout. The source URL contains only profile IDs.
2. In OBS, add a **Browser Source**, enter the URL and choose the desired canvas size. For a scene with two to four profiles, repeat the parameter, for example `/obs?camera=left&camera=right`. Each image is fitted into its tile.
3. Right-click the source and choose **Interact**. Sign in with your local Photographer username and password inside the source. OBS maintains its own browser session. When the session expires, use **Interact** and choose **Sign in to resume preview**.
4. Enable **Shutdown source when not visible** to release demand from inactive scenes. Stop all viewers before starting a capture or recipe on the same physical camera.

A live OBS tile displays the camera image against black. Login, waiting, busy, unsupported and disconnected states appear when needed. The scoped OBS session grants access to the display routes. Camera administration and WebSocket authentication use their own contexts. Keep the local launcher bound to loopback for use on the same computer.

## Camera sharing and limits

Up to four producers run per process. Each stores only its latest validated JPEG or PNG of at most 8 MiB and 16 million pixels and accepts up to 32 concurrent viewers. Clients poll sequentially. Legacy JSON snapshot requests can read an active feed without keeping it alive. CCAPI profiles for the same origin can share an unauthenticated transport when their effective configurations agree. Distinct credential-bound profiles report busy while one owns the device.

Canon USB profiles currently select the **first discovered Canon device**. Two USB profiles can show the same camera. A second USB name cannot select a second physical camera. Each mock profile represents an independent camera and participates in the same lease rules as capture. Folder playback can supply JPEG and PNG frames. Additional plugin backends need a physical lease identity to participate in shared preview.

Real-camera qualification requires the camera model, firmware and connection mode. For acceptance, open a guided view and OBS source together, observe decoded size and delivery rate, close both and verify a subsequent capture. Repeat after reconnecting and after OBS scene deactivation.
