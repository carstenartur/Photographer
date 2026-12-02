# Original import and verified backup

Sign in with a local Photographer account. Open **Original import** for the selected camera, choose **Browse card**, then **Import** beside a file. The card and folder distinguish identical filenames. **Import history** shows individual transfers, byte counts, duplicate detection, SHA-256 and backup status. Use **Download original** for the unchanged camera file. **Embedded JPEG preview** reads a CR3 preview only when available. Completed originals remain downloadable with the camera disconnected. The camera card is read-only throughout this workflow.

Interactive capture returns a single in-memory image and accepts originals up to 128 MiB. For larger originals already on the card, use **Original import**, which transfers files in bounded chunks up to 1 GiB. Unknown-length HTTP and Windows WPD capture bodies can use up to 128 MiB of temporary disk space while their size is checked.

## Camera transports

CCAPI uses the production endpoint catalog, enumerates the camera's advertised contents hierarchy, checks the selected object's size and modification date when available, and reads the main representation. A camera must provide a positive size through file information and honor Range for originals larger than 4 MiB. An ignored Range request is accepted only for a complete file fitting the first bounded read. A persisted selection must still belong to the currently advertised contents endpoint.

USB uses the device-advertised GetStorageIDs, GetObjectHandles, GetObjectInfo and GetPartialObject operations with a transport that can cap response sizes before allocation. The object handle, storage, parent, filename, size, sequence and camera timestamps bind the selection. WPD requires equivalent bounded transport support. Unsupported devices display an availability error. A malformed or interrupted native USB data phase closes that transport. Reconnect the device and retry the job. The next leased operation reopens a closed physical USB transport and checks the selected source again.

Each camera request returns up to 256 entries. The UI displays 20 at a time. **Next camera page** continues the camera scan beyond the current batch, across folders and cards. CCAPI snapshots storage and directory names and continues at the advertised page and file offset. Each request visits at most eight directory/page steps, including empty directories. USB inspects at most 256 handles per request and can retain up to 65,536 handles for one storage. The next request resumes from that handle index. Selection IDs and continuation IDs expire after ten minutes and belong to one local account, profile and source. If the card contents change while browsing, use **Browse card** to refresh the listing.

## Primary storage and recovery

Set the Spring property `camera.original-import.root` to a persistent directory owned by the application account. The default is `${user.home}/.photographer/originals`. For example, start the JAR with `--camera.original-import.root=/srv/photographer/originals`. Use a private directory on a filesystem supporting exclusive locks, atomic rename, hard links and durable writes. Only one running application can own a store. Container deployments must mount this directory on a persistent volume.

The journal records acceptance before the server acknowledges a job. One worker imports up to 1 GiB per original, in chunks of at most 4 MiB. It obtains the same exclusive camera lease used by other workflows, reads the source twice under that lease and checks metadata, ranges, byte counts, CR3 signature and SHA-256. The second pass detects content changes even when filenames, sizes and timestamps stay the same. The displayed byte count covers the staging pass. Verification still runs after that reaches the declared length. The hash is computed locally. An independently re-read staged file is published under its digest, and an existing digest-path object is verified before reuse. No source filename controls a destination path.

Interrupted transfers become retryable on reopening the store. A retry rereads the camera file from byte zero. A recorded publication intent can recover already-verified bytes without camera access. The queue holds 16 waiting tasks and an active task. Three primary attempts are available per job. The history limit is 4,096 jobs per store; preserve the full directory when archiving or migrating it. The API does not delete jobs, originals or card contents.

## Independent backup

An administrator can set `--camera.original-import.backup-root=/mnt/photo-backup/originals`. Provision that absolute directory on the intended mounted disk or share and create an empty regular file named `.photographer-backup` **on that volume**. Leave the underlying unmounted directory without the marker. Grant the application account write access and configure share credentials at the host. Use a separate physical device or share for protection against primary disk failure. The application rejects overlapping directories and symlinked roots.

After the primary is verified, the worker stages a secondary copy on the backup filesystem, flushes it, checks the length and SHA-256 there, and publishes it without replacing an existing file. **Retry backup** needs only the primary disk and the configured destination. An absent marker, unavailable mount, conflicting existing file or unsupported filesystem leaves the verified primary available. An interrupted secondary operation can leave a hidden staging file on that volume; verify that no application is writing there before removing stale staging files. The secondary store contains hash-named original bytes. Preserve the primary journal separately to retain filenames, account ownership and history.

## API and qualification

All routes require local authentication. Each item ID, job, preview and download is checked against its account. Send the following paths below `/api/v1`.

| Method and path | Result |
| --- | --- |
| `GET /cameras/{camera}/originals` | Bounded listing with opaque selection IDs. Pass the returned `nextCursor` as the `cursor` query parameter to continue. |
| `POST /cameras/{camera}/imports` | Accept one selection using a JSON object with an `itemId` field |
| `GET /imports`, `GET /imports/{id}` | Account history or a single job |
| `POST /imports/{id}/retry`, `POST /imports/{id}/cancel` | Retry from the beginning or stop a pending/running transfer |
| `POST /imports/{id}/backup-retry` | Retry a failed independent secondary copy |
| `GET /imports/{id}/original`, `GET /imports/{id}/preview` | Original attachment or available embedded JPEG |

The automated tests use a small synthetic CR3, checked-in PowerShot G5 X Mark II RAW and C-RAW originals, simulated PTP responses and mock CCAPI HTTP exchanges. The fixture imports compare every output byte and independent SHA-256 reference values. Physical camera/firmware, OS-driver and network-filesystem qualification require measurements on the intended installation.
