# PhotoCleaner - photo tools for Android

One app with four functions for a photo library on the phone. It opens with a start screen that
offers the choice between them:

| Function | What it does | Details |
|---|---|---|
| **Duplicates** | Finds photos of the same scene taken several times (bursts, retakes, re-saves), groups them and lets you delete everything but the best shot. | [below](#duplicates) |
| **Geo** | Finds photos and videos without a location and adds one: copied from a similar file (matched by name and time, or by how it looks) or set by hand on a map. | [docs/geo.md](docs/geo.md) |
| **Timeline** | Lays photos and videos out by capture date and lets you fix a wrong or missing date by dragging a file to another day. Files can be renamed after their capture date. | [docs/timeline.md](docs/timeline.md) |
| **Thumbnails** | Makes copies of the photos in a folder that are at most 2048 pixels wide or high, with their metadata and location, in `Photos/<year>/<folder>`. | [docs/thumbnails.md](docs/thumbnails.md) |

Every function works on a folder you pick with the system picker (Storage Access Framework) and
includes its subfolders – Thumbnails takes only the photos directly in it. Geo and Timeline were separate apps (GeoFinder, Photo Timeline) before
they were merged into this one.

Kotlin · Jetpack Compose · Material 3 · Room · Coroutines · Coil · MediaPipe · osmdroid · minSdk 26

---

## One app, four functions

- **Start screen** (`ui/start/StartScreen.kt`): one card per function. The Back arrow in a
  function's title bar, or the system Back gesture, returns to it.
- **One activity, one navigation graph** (`ui/navigation/AppNavGraph.kt`): `start`, `duplicates`,
  `results`, `geo`, `timeline`, `thumbnails`.
- **Each function keeps its own folder choice and its own state.** Leaving a function does not
  stop or reset it: a Duplicates scan lives in `AppContainer`, and the view models of Geo,
  Timeline and Thumbnails are scoped to the activity, so a running scan or a half-done review is still there
  when you come back.
- **Interrupted writes are repaired when the app starts** (`di/StartupRecovery.kt`), before any
  function opens. Geo puts back files whose write was cut short, then Timeline completes saves
  that were interrupted. As separate apps each did this for itself on start; in one app the
  repairs run first so that no function reads or changes a file another one has yet to repair:
  every scan (Duplicates, Geo, Timeline), Thumbnails and Geo's diagnostics wait for them. What was repaired
  is reported on the screen of the function it belongs to.
- **Geo and Timeline write to the same files, so each checks before it writes or undoes.** Every
  write, undo and start-up repair of either function runs under one lock (`di/MediaWrites.kt`),
  so two of them never overlap. A scan does not write, but it keeps what it read, so every
  file a scan or Thumbnails reads goes through `MediaWrites.reading`: a read
  that a write came across is done again, and what it gave is not kept. What either function could not finish on a file – for Timeline a
  whole-file save or an in-place write that was cut short, for Geo a write it could not take
  back – is settled before either function writes to that file again
  (`timeline/PendingWrites.kt`), whichever picked folder the file is reached through, and
  under whichever of the two ids the storage provider has for a file of Documents
  (`di/DocumentKey.kt`). An undo, in either function, is refused when the file no
  longer holds what the write left in it – for example a Geo undo after Timeline changed the
  date of the same photo. What the write left is more than the bytes it changed. Where Geo
  moved a video's header to the end of the file, it includes the old header left behind as
  free space, which the undo makes the header in use again. Where Timeline wrote a date in
  place, it includes the whole date and zone the file gave afterwards, not only the fields
  that changed. An undo that can never work any more – the file was changed, the
  copy kept for it is damaged or gone – is not offered again.
- **A repair never writes over a file it does not recognise, or from a copy it cannot trust.**
  Before a write that was cut short is completed or taken back, the app checks that its own
  copy is still what it put away (SHA-256) and that the file is still the one the write was
  made to. Where only part of a file is rewritten (a video's header, a date in place), the
  file is recognised by a sample of everything the write does not touch
  (`di/ContentSample.kt`), because another file can hold the same bytes in the rewritten
  places. A file that was replaced by another one in the meantime is left as it is, and the
  copy goes where its owner can find it (`di/RecoveredFiles.kt`): the album
  `PhotoCleaner recovered` in `Pictures`, `Movies` or `Download` on Android 10 and later, the
  app's own folder `Android/data/pl.przeor.photocleaner/files/recovered` on Android 9 and
  earlier. A copy the album would not take stays in that folder only for the time being:
  the app tries the album again on every start, and the start screen offers to save such
  copies to a folder of your choice. A file that merely cannot be reached – its SD card is out, its provider is
  offline, the folder it was picked through does not answer – is not taken for deleted: the
  copy waits and the repair is tried again on every start (`timeline/io/Presence.kt`). A file
  its provider says was deleted is given up, in Geo as in Timeline, and the copy of a photo
  goes to the same album.
- **What cannot be read is not taken for empty.** A folder of unfinished writes that cannot be
  listed, or a record of one that cannot be read right now, stops every write until it can:
  the unfinished write may belong to the very file about to be written. A folder its
  provider is still loading (a cloud drive answers at once with the part it has so far) is
  asked for again until the listing is complete; one that is not 30 seconds after it was first
  asked for (the time the provider takes over its answers counts too), or comes
  with an error, counts as a folder that cannot be listed, not as one with fewer files
  (`di/FolderListing.kt`). When that folder is the picked one, the scan fails. When it is a
  subfolder, the scan goes on without it and says how many were left out, for as long as its
  result is on screen: Geo in the summary, Timeline above the timeline, Duplicates on the scan
  card and above the results. A scan that is cancelled stops asking and waiting: it is asked
  whether to go on before each folder, each question to the provider and each wait. A file whose size
  its provider does not tell is not written to. A file whose metadata could not be read when
  the folder was scanned only looks like one without a date or position: Geo leaves it out,
  and Timeline reads it again before a write and writes only when it then turns out to have
  no date. Timeline reads every file again before it writes a date, and writes only when the
  file still holds what the list shows for it, the same date in the same zone or none
  (`DateWriter.refusal`): the list may be what an earlier run remembered, or older than a change
  made by another app. A video that neither the header parser nor the system's reader could open counts
  as unread, not as one without a date. A file Geo could only read in a way that may hide
  the position – read-only, on the phone's own storage – is left out as well: finding no
  position there says nothing about the file.
- **A file is looked at once more right before it is written over.** Making the new version
  of a photo takes a while, and the lock the app writes under does not hold other apps off.
  Both Geo and Timeline compare the file with what the new version was made from just before
  the write; when it has changed, nothing is written and the message asks to try again.
- **Code layout:** the duplicate finder sits directly in `pl.przeor.photocleaner`, Geo in
  `pl.przeor.photocleaner.geo`, Timeline in `pl.przeor.photocleaner.timeline`. Neither depends
  on the duplicate finder. They meet in two places only: each settles what the other left
  unfinished on a file before it writes to it (`timeline/PendingWrites.kt`,
  `geo/GeoBackups.kt`), and Timeline's scanner walks the folder tree with Geo's `TreeWalker`
  and `inParallel`.

## Permissions and network

Reading and writing the files needs no permission: the folder grant covers it. The manifest
declares the following for what the grant does not cover.

| Permission | Used by | Why |
|---|---|---|
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_EXTERNAL_STORAGE` (up to Android 12) | Duplicates, Geo, Thumbnails | Duplicates locates a photo in MediaStore to move it to the system Trash. Geo and Thumbnails need them together with the next one. |
| `ACCESS_MEDIA_LOCATION` | Geo, Thumbnails | Without it Android removes the location from what the app reads: files that have one would look as if they had none, and thumbnails would lose it. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Geo | Map tiles (OpenStreetMap) of the manual location picker. `ACCESS_NETWORK_STATE` comes from a MediaPipe dependency. |
| `MANAGE_EXTERNAL_STORAGE`, `WRITE_EXTERNAL_STORAGE` (up to Android 10) | Timeline, Geo, Thumbnails | Asked for only from the Timeline screen, where it is optional, and from Thumbnails, which needs it to create folders under `Photos`. It lets the app set a file's modification time to the new capture date, which Samsung Gallery uses as the date of a video. With it Geo gives a file back the modification time it had before a position was written to it. Google Play restricts this permission. |

A copy the app has to set aside (see above) is added to the shared `Pictures`, `Movies` or
`Download` folder through MediaStore, which needs no permission on Android 10 and later. The
app's own `recovered` folder is left out of Android's backup and device transfer
(`res/xml/backup_rules.xml`, `res/xml/data_extraction_rules.xml`), like the safety copies its
content comes from.

The app's own code sends no file and no metadata anywhere; the only network traffic is map tiles
while the Geo map is open. MediaPipe (used by Geo to compare how files look) would by default
report usage statistics to Google; that is switched off in `AndroidManifest.xml` by removing its
upload backend. After upgrading MediaPipe check that the merged manifest still has no
`CctBackendFactory` entry:

```bash
aapt2 dump xmltree app/build/outputs/apk/debug/app-debug.apk --file AndroidManifest.xml | grep -i cct
```

MediaPipe 1.x runs on LiteRT. Its native runtime is all the image embedder needs; LiteRT's Java
API is left out in `app/build.gradle.kts`, because it would bring Play "AI delivery", WorkManager
and four more permissions (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`,
`RECEIVE_BOOT_COMPLETED`) into an app that never downloads a model. After upgrading MediaPipe
also check that the permissions are still the ones in the table above:

```bash
aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | grep uses-permission
```

## Build & run

Requirements: JDK 17 and an Android SDK with **SDK Platform 37.1** and **Build-Tools 36.0.0**
(`sdkmanager "platforms;android-37.1" "build-tools;36.0.0"`). The Gradle wrapper is part of the
repository and downloads Gradle 9.9.4 on first use.

```bash
./gradlew assembleDebug
```

```bash
./gradlew testDebugUnitTest
```

APK: `app/build/outputs/apk/debug/app-debug.apk`. The unit tests run on the JVM, without a phone,
and cover all four functions and the start-up repair. For the duplicate finder that is the image
hashes, the matching rules, the grouping, the EXIF date reader and the fingerprint cache on a real
SQLite database; the scan itself and the screens are not covered.

| Component | Version | Notes |
|---|---|---|
| Android Gradle Plugin | 9.5.3 | Kotlin is compiled by the plugin itself (built-in Kotlin); there is no separate `kotlin-android` plugin |
| Kotlin + Compose compiler | 2.5.0 | set by the `org.jetbrains.kotlin.plugin.compose` plugin version |
| KSP | 2.3.16 | Room's code generator |
| compileSdk / targetSdk / minSdk | 37.1 / 35 / 26 | compileSdk is required by the Compose libraries; raising targetSdk changes how the system treats the app and needs a check on a phone |
| Compose BOM | 2026.12.00 | ui and foundation 1.13.1, material3 1.5.0 |
| core-ktx, activity-compose, lifecycle, navigation-compose | 1.20.0, 1.13.1, 2.11.1, 2.10.2 | |
| Room | 3.0.3 | package `androidx.room3`. Needs an SQLite driver: the system's SQLite (`AndroidSQLiteDriver`) in the app, `sqlite-bundled-jvm` 2.7.1 in unit tests. A cache written by Room 2 opens unchanged |
| exifinterface, documentfile | 1.4.2, 1.1.0 | |
| kotlinx-coroutines | 1.11.0 | |
| MediaPipe tasks-vision | 1.5.0 | asks for Android 9 (API 28): the manifest overrides that, and on Android 8 the neural model is simply not loaded. LiteRT's Java API is excluded, see [Permissions and network](#permissions-and-network) |
| Coil | 3.7.0 | package `coil3`; no network module, the app only shows `content://` files |
| osmdroid | 6.1.20 | |

The APK carries MediaPipe's native library for **arm64-v8a** only (current phones); it does not
install on a 32-bit device or an x86 emulator. Add other architectures to `abiFilters` in
`app/build.gradle.kts` (7-15 MB each). Code shrinking (R8) is off: MediaPipe and osmdroid ship no
rules for it, and hand-written ones would have to be proven on a device. A debug APK from a clean
build is about 58 MB, 12 MB of it LiteRT's native runtime that MediaPipe 1.x needs.

The image model used by Geo, `app/src/main/assets/models/mobilenet_v3_large.tflite` (10.9 MB,
Apache 2.0), comes from
`https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_large/float32/1/mobilenet_v3_large.tflite`.

## Project layout

```
app/src/main/java/pl/przeor/photocleaner/
├─ PhotoCleanerApp.kt          Application: AppContainer, app-wide image loader
├─ MainActivity.kt
├─ di/
│  ├─ AppContainer.kt          hand-rolled DI: Room, SettingsStore, ScanEngine, StartupRecovery (app-scoped)
│  ├─ StartupRecovery.kt       repairs interrupted writes of Geo and Timeline before any function opens
│  ├─ MediaWrites.kt           the one lock every write, undo and repair of Geo and Timeline holds
│  ├─ DocumentKey.kt           tells that two addresses mean one file, whichever picked folder they go through
│  ├─ ContentSample.kt         a sample of what a write leaves alone, to tell the file from another one later
│  ├─ FolderListing.kt         lists a folder whole: waits for a provider that is still loading it
│  └─ RecoveredFiles.kt        where copies go that can no longer be written where they belong
├─ ui/
│  ├─ start/StartScreen.kt     the start screen: choice between the four functions
│  ├─ navigation/AppNavGraph.kt
│  ├─ home/                    Duplicates: HomeScreen, HomeViewModel
│  ├─ results/                 Duplicates: ResultsScreen, ResultsViewModel, GroupCard, FilterSheet
│  ├─ common/Format.kt
│  └─ theme/Theme.kt
├─ analysis/                   Duplicates
│  ├─ ImageHasher.kt           aHash / dHash / pHash / HSV histogram, area-average resampler, DCT
│  ├─ Similarity.kt            Hamming, histogram intersection, haversine
│  ├─ FeatureExtractor.kt      decode small bitmap → HashResult + EXIF → ImageFeatureEntity
│  ├─ DuplicateGrouper.kt      union-find grouping under MatchSettings (cancellable)
│  ├─ MatchSettings.kt         filter model + presets + chip labels
│  └─ Model.kt                 ImageFeatures, DuplicateGroup
├─ data/                       Duplicates
│  ├─ db/Database.kt           Room entity / DAO / database
│  ├─ media/FolderScanner.kt   walks a SAF tree with DocumentsContract
│  ├─ media/ExifReader.kt      GPS + DateTimeOriginal
│  ├─ media/SystemTrash.kt     moving photos to the system Trash
│  └─ prefs/SettingsStore.kt   folder URI, recursive flag, MatchSettings persistence
├─ processing/ScanEngine.kt    Duplicates: scan orchestration + ScanState (Idle/Running/Done/Error)
├─ geo/                        Geo - see docs/geo.md
│  ├─ GeoFinderViewModel.kt, FixOperations.kt, GeoBackups.kt, ReviewCounts.kt, UiState.kt
│  ├─ io/  meta/  model/  safety/  scan/  vision/
│  └─ ui/                      GeoFinderApp (root), ReviewScreen, LocationPicker, FullScreenViewer
├─ timeline/                   Timeline - see docs/timeline.md
│  ├─ TimelineViewModel.kt, UiState.kt
│  ├─ io/  meta/  model/  scan/
│  └─ ui/                      TimelineApp (root), TimelineGrid, dialogs
└─ thumbnails/                 Thumbnails - see docs/thumbnails.md
```

---

## Duplicates

### Screens

**Duplicates home**
- Pick a folder with the system picker (Storage Access Framework – no storage permission needed).
- "Include subfolders" toggle.
- **Start scan** → progress card with percentage, `done / total`, current file name, cache hits and unreadable files, Cancel button.
- A picked folder that cannot be listed ends the scan with an error. Subfolders that cannot be listed are left out, and the finished scan says how many: their photos were not compared with anything.
- Cache size + "Clear cache".
- When the scan finishes the app jumps to the results screen automatically.

**Duplicates**
- Summary bar: number of groups, photos involved, reclaimable bytes, and chips showing the active matching rules.
- Below it, for as long as the results are shown, a note with the number of subfolders the scan could not read (when there were any).
- One card per group, best photo first (highest resolution, then largest file). Thumbnails show resolution, size, date and a GPS marker.
- Tap a photo to open it full screen (`PhotoViewer`): swipe through the photos of its group, each with its
  resolution, size and date.
- **Move to Trash** in the viewer moves the photo on screen to the system Trash (Android 11 and later), after the
  system's own confirmation. Nothing is deleted outright: the photo can be restored from the gallery's bin until
  the system empties it. It leaves the results and the cache once MediaStore says that it is in the Trash.
- The Trash exists only in MediaStore, while the scan works on documents of the picked folder. The photo is looked
  up there by the path of its file and by nothing else (`SystemTrash.mediaUriOf`). A folder picked through the
  storage provider's Documents root (document ids that begin `home:`) is the Documents folder of the primary
  volume. A photo the media library does not have at that path – a folder of a cloud provider, a file that is not
  indexed – is not moved, and the screen says so. It is never looked up by name and size: among duplicates that
  finds the copy in another folder. The media library failing, or giving no answer at all, is reported as that,
  not as a photo it does not have.
- **Filters** (⚙ tune icon) open a bottom sheet – see below. Groups recompute live while you drag.

---

### Design: where does the algorithm selector belong?

**On the results screen, not the home screen.** The work is split into two phases:

| Phase | Cost | Depends on filters? | Where |
|---|---|---|---|
| **Feature extraction** – decode, aHash, dHash, pHash, colour histogram, EXIF GPS + time | expensive (I/O + decode per photo) | **No** – everything is always computed | `ScanEngine` / `FeatureExtractor`, cached in Room |
| **Matching** – compare cached features pairwise, union‑find into groups | cheap (bit ops in memory) | **Yes** | `DuplicateGrouper`, re‑run on every filter change |

Because extraction never depends on which algorithm you choose, all fingerprints are computed once per file and the
filters only affect the cheap step. The user can therefore flip algorithms, drag thresholds or toggle GPS/time on the
results screen and see groups update in well under a second, with no rescan. The home screen stays minimal.

---

### Matching algorithms (all computed, individually switchable)

| Rule | What it does | Default |
|---|---|---|
| **pHash** (perceptual) | 32×32 grayscale → 2‑D DCT → 8×8 low frequencies → bits vs. median. Robust to resizing, compression, small edits. | on, Hamming ≤ 12 |
| **dHash** (difference) | 9×8 grayscale, bit = left < right neighbour. Encodes gradients; fast, good for bursts. | on, Hamming ≤ 12 |
| **aHash** (average) | 8×8 grayscale, bit = pixel > mean. Loose; finds more incl. false positives. | off, Hamming ≤ 8 |
| **Colour histogram** | 8 hue × 4 sat × 4 val bins, histogram intersection. Same scene, different framing. | off, ≥ 85 % |
| Require all to agree | AND instead of OR across the enabled visual rules. | off |
| **GPS proximity** | Haversine distance between EXIF positions must be ≤ N metres. Option to skip when a photo has no GPS. | off, 100 m |
| **Time window** | Photos must be taken within N minutes (EXIF, else file date). Also turns the O(n²) comparison into a sliding window → big speed‑up on large libraries. | off, 10 min |

Presets **Strict / Balanced / Loose** set the visual rules in one tap; GPS and time settings are kept.

Sanity check of the hash design (Python port of the same code, synthetic scenes): identical → 0 bits,
resized+recompressed → 1–2, hand‑held burst shifts → 8–16, unrelated scenes → 24–40. So the default 12 separates
well, and the colour histogram (0.90 for shifted shots vs. 0.05–0.17 unrelated) is what rescues looser framing in the
Loose preset.

---

### Cache

Room table `image_features`, one row per file keyed by `<authority>|<documentId>` (so it survives picking a
different parent folder). A file of the Documents folder has two document ids – `home:…` and
`primary:Documents/…`, depending on where in the picker its folder was chosen – and one key, the latter
(`DocumentKey.oneId`). A row an earlier version kept under `home:…` is never read again and stays until
"Clear cache". A row is reused when `size` and `lastModified` are unchanged; otherwise the file is
re‑analysed. Unreadable files are stored as `failed = true` so they aren't retried every scan; a scan that takes
such a row from the cache still counts the file among the unreadable ones (`remembered` in `ScanEngine.kt`), so the
number does not drop to zero on the second scan. Moving photos to the Trash removes their rows; "Clear cache" on
the home screen wipes the table.

Geo gives a file back its modification time after it wrote a position to it, and such a write may leave the size
as it was. Size and time then no longer tell the two versions apart, so Geo drops the row of that file
(`ScanEngine.forget`) and the next scan reads it again. The row goes inside the write, before the time is given
back: closing the app in between cannot leave an old row that passes for the file, and when the row cannot be
dropped the time is not given back. A scan that is running at that moment may have read the file before the
write, so it puts nothing of that file into the cache (`stillCurrent`); its result on screen may still show the
file as it was, the next scan does not.

Rows are ~600 bytes (three 64‑bit hashes + 128 floats + metadata), so 20 000 photos ≈ 12 MB.

---

#### Scan pipeline (`ScanEngine.runScan`)
1. `FolderScanner` lists images (one `query()` per directory; hidden dirs like `.thumbnails` skipped,
   a directory its provider is still loading is waited for). The picked folder failing fails the
   scan (`ScanState.Error`); a subfolder that cannot be listed is left out and counted
   (`ScanState.Done.unreadableFolders`). Cancel is looked at before each directory, each question
   and each wait, since the listing is blocking code. Photos in the system Trash are left out:
   the Trash keeps them in place under hidden names, which the listing skips, and what MediaStore
   reports as trashed is matched by where the file is (`SystemTrash.withoutTrashed`) – so a photo
   that now has the name a trashed one used to have is scanned like any other.
2. Load all cache rows, split entries into hits / misses.
3. Misses go through a channel to `min(cores, 6)` worker coroutines running `FeatureExtractor`. Each file is read
   through `MediaWrites.reading`: Geo and Timeline may be writing to it at that moment, and a read that a write
   came across is done again instead of being cached.
4. Results stream to a writer coroutine that upserts in batches of 32, without the files Geo wrote to since the
   scan began (`ScanEngine.forget`).
5. Progress (`ScanState.Running`) is published after every image; `ScanState.Done` carries the feature list.
6. `ResultsViewModel` combines that list with the debounced `MatchSettings` and runs `DuplicateGrouper`
   with `mapLatest`, so dragging a slider cancels stale computations.

---

---

### Notes & limitations

- **Permissions:** scanning works inside the folder grant alone; see [Permissions and network](#permissions-and-network)
  for what the app as a whole declares.
- **Orientation:** hashes are computed on the stored pixels, ignoring EXIF rotation. Shots from the same burst share
  orientation so this rarely matters; thumbnails (Coil) are shown correctly rotated.
- **Scale:** pairwise matching is O(n²) with tiny constants – ~10 k photos group in well under a second on
  hashes alone; the colour histogram is the slowest rule. Enabling the time window makes it near‑linear.
- **Background execution:** the scan runs in an app‑scoped coroutine, so navigating between screens is fine, but
  the OS may kill the process if the app is backgrounded for a long scan. Wrapping `ScanEngine` in a foreground
  service (or WorkManager) is the natural next step.
- **HEIC** decodes on API 28+; on 26/27 such files are marked unreadable.
- **Trash:** needs Android 11 or later and a folder on the device's own storage or a memory card, which is where
  MediaStore knows files by their path.

### Ideas for later
- Foreground service + notification for very large libraries.
- BK‑tree / multi‑index hashing to make hash matching sub‑quadratic without the time filter.
- On‑device embeddings (e.g. a small CLIP/MobileNet via TFLite) as a fifth, semantic similarity rule.
- Exact‑duplicate short‑cut via file size + SHA‑1 before hashing.
