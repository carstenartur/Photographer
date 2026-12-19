# Canon PTP observations

These [MIT-licensed](../../LICENSE) tools compare the USB traffic produced by
ordinary camera operations. They run offline with Python 3.10+ (standard library
only), outside Maven and the product. They never open a camera, record live
traffic, replay commands or install drivers.

## Record a controlled pair on Windows

**Keep recordings outside the checkout.** A USBPcap recording can include
other devices on the same root hub, private pictures and device identifiers.
Use only authorized software on your own isolated test setup. A display filter
does not prevent unrelated traffic from being recorded.

1. Create a private folder, e.g. `%LOCALAPPDATA%\Photographer-USB`.
   Use [Wireshark with USBPcap](https://wiki.wireshark.org/CaptureSetup/USB).
   Identify the camera's root hub and decimal USB bus and device address in
   the USB details. Confirm the Canon device yourself; the address can change
   after reconnection. Select only the camera for capture. Do not record a
   shared hub with keyboards, storage or other users' devices.
2. Keep Photographer and other camera clients closed. Note the camera model,
   firmware, USB mode, lens, shooting mode and EOS Utility version locally.
   Use the same settings, subject and starting focus for both runs.
3. Start recording before opening EOS Utility. On a supported body, set
   [focus bracketing](https://cam.start.canon/de/S003/manual/html/UG-03_RemoteCamera_0040.html)
   to **3** shots, trigger once, wait for the sequence and transfers to finish,
   then stop at a complete transaction boundary. Save as `a.pcapng`.
   Repeat from the same initial state with **5** shots as `b.pcapng`.
   Record how many images were actually taken. Repeat in reverse order to
   check whether differences follow the setting rather than the run order.

## Inspect and compare

PowerShell, from the repository root. Replace `1:7` with the camera address.
If B used another address, add `--camera-b 1:9` to `compare`.

```powershell
$tool = 'tools\canon-ptp\ptp_trace.py'
$lab = Join-Path $env:LOCALAPPDATA 'Photographer-USB'
py -3 $tool inspect "$lab\a.pcapng" --camera 1:7 --out "$lab\a.json"
py -3 $tool compare "$lab\a.pcapng" "$lab\b.pcapng" --camera 1:7 --shots 3 5
```

`--out` creates a new UTF-8 JSON file and refuses to overwrite an existing
file. Without it, JSON goes to stdout. No filenames, absolute times, USB
addresses, transaction IDs, property values, object handles or payloads are
included. Keep the originals private; review even reduced reports before
sharing. For clean-room implementation, write up only repeatable interface
observations and use synthetic fixtures, not raw traces or Canon software.

- `inspect` pairs commands with responses, records relative microseconds,
  distinguishes half/full presses and reports interrupt and EOS GetEvent
  notifications. Unknown operations retain their numeric codes only.
- `compare` reports counts and differences (B minus A). `acceptedShutterRequests`
  counts successful `InitiateCapture` and EOS full presses, not photos.
  One accepted request in both runs with more object events in B is consistent
  with camera-side sequencing, not proof: RAW+JPEG can produce multiple objects.
- `changedScalarWrites` lists properties whose successful scalar write sequences
  differ. With `--shots`, `shotCountCandidates` requires exactly one successful
  scalar write per run matching the respective number. A match is a hypothesis,
  not a documented property or permission to send it. Packed settings and
  unchanged settings may not produce such a write.

Input: uncompressed USBPcap (link type 249), PCAP 2.4 or single-interface,
single-section PCAPNG 1.0 with Enhanced Packet Blocks. ETW `.etl` files are
not PCAP. Use full packets and short runs (16 MiB record limit, 1 MiB EOS
event list, up to 100,000 timeline entries). If a transfer or transaction
is incomplete, repeat the recording rather than guessing missing bytes.

## Offline checks and sources

```powershell
py -3 tools\canon-ptp\test_ptp_trace.py
```

The tests generate temporary synthetic captures. They do not establish support
for any camera. File layouts: [PCAP](https://datatracker.ietf.org/doc/draft-ietf-opsawg-pcap/),
[PCAPNG](https://datatracker.ietf.org/doc/draft-ietf-opsawg-pcapng/) and
[USBPcap](https://desowin.org/usbpcap/captureformat.html). PTP layouts and
labels follow the project's [container](../../camera-ptp/src/main/java/com/photographer/ptp/core/PtpContainer.java),
[EOS constants](../../camera-ptp/src/main/java/com/photographer/ptp/canon/CanonConstants.java),
[event parser](../../camera-ptp/src/main/java/com/photographer/ptp/canon/CanonEventParser.java)
and [scalar writes](../../camera-ptp/src/main/java/com/photographer/ptp/session/PtpCamera.java).
