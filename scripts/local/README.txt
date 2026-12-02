Photographer portable local application

Requirements: Java 25 or newer. No Maven, Node.js, Docker or Canon account is
needed to run this distribution. Native USB support depends on the host OS,
device permissions and camera transport. Camera capabilities are checked at
runtime; this package does not qualify every camera/firmware/OS combination.

Extract the whole archive into a directory where you can write files.
Linux/macOS: bash photographer.sh
Windows:     .\photographer.ps1

Use an installed Java runtime or set JAVA_HOME. If PowerShell blocks scripts,
review the file and use your organization's usual signed-script policy; the
launcher does not change system execution policy.

The launcher asks for a local admin password without displaying it. Open
http://127.0.0.1:8080 and sign in as admin. The application binds to loopback.
After the first start, the account is stored in the local database; reuse its
password. An environment value does not reset a previously created account.

Profiles, jobs, camera originals, recipe history and captured frames persist
under the adjacent data directory. Back up that whole directory while the
application is stopped. Do not run two application instances on one data
directory. PHOTOGRAPHER_DATA_DIR selects another durable local directory.
PHOTOGRAPHER_JAR selects a JAR elsewhere. Extra launcher arguments are passed
to Spring Boot, e.g. --server.port=8081.

The optional camera.original-import.backup-root setting selects an existing
secondary volume with a .photographer-backup marker. See the original import
guide before configuring independent backup. A failed secondary copy leaves
verified primary originals downloadable.

Guides:
https://github.com/carstenartur/Photographer/blob/main/docs/quickstart.md
https://github.com/carstenartur/Photographer/blob/main/docs/original-import.md
https://github.com/carstenartur/Photographer/blob/main/docs/guided-preview.md
https://github.com/carstenartur/Photographer/blob/main/docs/capture-recipes.md

Camera Wi-Fi must be reachable from the computer running this JAR. The browser
is a client of that local backend, including when used on a phone. OBS Browser
Source uses its own local sign-in via Interact; no credentials go in its URL.
