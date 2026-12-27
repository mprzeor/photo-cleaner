# PhotoCleaner - photo tools for Android

One app with four functions for a photo library on the phone. It opens with a start screen that
offers the choice between them:

| Function | What it does | Details |
|---|---|---|
| **Duplicates** | Finds photos of the same scene taken several times (bursts, retakes, re-saves), groups them and lets you delete everything but the best shot. | [below](#duplicates) |
| **Geo** | Finds photos and videos without a location and adds one: copied from a similar file (matched by name and time, or by how it looks) or set by hand on a map. | [docs/geo.md](docs/geo.md) |
| **Timeline** | Lays photos and videos out by capture date and lets you fix a wrong or missing date by dragging a file to another day. Files can be renamed after their capture date. | [docs/timeline.md](docs/timeline.md) |
| **Thumbnails** | Makes copies of the photos in a folder that are at most 2048 pixels wide or high, with their metadata and location, in `Photos/<year>/<folder>`. | [docs/thumbnails.md](docs/thumbnails.md) |

Every function works on a folder of the phone's own storage and includes its subfolders –
Thumbnails takes only the photos directly in it. Geo and Timeline were separate apps (GeoFinder,
Photo Timeline) before they were merged into this one.

Kotlin · Jetpack Compose · Material 3 · Coroutines · Coil · MediaPipe · osmdroid · Android 16 and later

---

## One app, four functions

- **Access first** (`ui/start/AccessGate.kt`): the app asks for access to all files and to photos and
  videos with their location before it shows anything else, see
  [Permissions and network](#permissions-and-network).
- **Start screen** (`ui/start/StartScreen.kt`): the folder, one for all functions, and below it one
  card per function. The cards can be tapped once a folder is chosen. The Back arrow in a function's
  title bar, or the system Back gesture, returns here, and only here the folder can be changed.
- **Files are read right where they are** (`files/`): all functions list folders and open files with
  the same small code, by their path in the phone's storage. The system's folder picker is used only
  to choose the folder (`ui/common/FolderPicker.kt`). One opened there through a shortcut such as
  Downloads does not say where it is, and the app asks to choose it through the phone's storage.
  Files and folders whose name begins with a dot are left out: `.thumbnails`, and photos in the
  system Trash, which keep their place under a hidden name.
- **One activity, one navigation graph** (`ui/navigation/AppNavGraph.kt`): `start`, `duplicates`,
  `results`, `geo`, `timeline`, `thumbnails`.
- **One thing at a time.** A scan covers the screen with its progress and a **Cancel** button
  (`ui/common/ProgressDialog.kt`), and while a write or an undo runs, its screen cannot be left. The
  phone's screen stays on during a scan.
- **Leaving a function for the start screen ends it.** Its view model goes, and with it the results
  of the scan, an unfinished Geo review (after a question) and the **Undo**; what was written stays
  in the files. Only choices are remembered: the folder, and for Duplicates the subfolders switch and
  the matching rules. So no function ever shows what another one has changed since.
- **A photo or a video is changed by putting a changed copy in its place** (`files/SafeWriter.kt`).
  Geo and Timeline both write this way:
  1. The original is copied into the app's own storage, for **Undo**.
  2. A second copy is made in the folder of the file, under the hidden name `.photocleaner.tmp`. The
     new date or position goes into that copy, is read back from it, and the copy is flushed to storage.
  3. The copy gets the modification time the file is to have.
  4. When the size and the modification time of the file are still what they were in step 1, the
     copy takes its name. That is one step for the file system. Otherwise somebody else has
     written to the file, and it is left as it is.
  5. The media library reads the file again.

  The app can be closed at any moment: the name of the file always leads to a whole file, the old
  one or the new one, so nothing is repaired afterwards. What can stay behind is the hidden copy.
  It goes with the next write in that folder. The price is time and room: a write copies the file
  twice, also a long video of which a few bytes change, and as long as the write can be undone the
  original takes up its size once more (when the app is closed before that, until its next start).
- **Undo takes back the last write**, until its function is left or the app is closed. A write that
  fails leaves the undo of the one before it. The original comes back the same way, byte for byte
  and with its modification time. When somebody else has written to the file since (its size or
  modification time is another one), the undo is refused and no longer offered.
- **What cannot be read is not taken for empty.** When the picked folder cannot be listed, the scan
  fails. When it is a subfolder, the scan goes on without it and says how many were left out, for as
  long as its result is on screen: Geo in the summary, Timeline above the timeline, Duplicates on
  the scan card and above the results. A file whose metadata could not be read when the folder was
  scanned only looks like one without a date or position: Geo leaves it out, and Timeline reads it
  again before a write and writes only when it then turns out to have no date. Timeline reads every
  file again before it writes a date, and writes only when the file still holds what the list shows
  for it, the same date in the same zone or none (`DateWriter.refusal`): the list may be older than
  a change made by another app. A video that neither the header parser nor the system's reader could
  open counts as unread, not as one without a date.
- **Code layout:** the duplicate finder sits directly in `pl.przeor.photocleaner`, Geo in
  `pl.przeor.photocleaner.geo`, Timeline in `pl.przeor.photocleaner.timeline`, Thumbnails in
  `pl.przeor.photocleaner.thumbnails`. What they share is in `files/`, and in `vision/` for Geo and
  Duplicates. They need nothing from each other.

## Permissions and network

The app asks for the first three once, before the start screen, and does not go on without them.

| Permission | Used by | Why |
|---|---|---|
| `MANAGE_EXTERNAL_STORAGE` (access to all files) | all functions | Listing, reading and writing the files in the folders of the phone, creating the folders for thumbnails, and setting a file's modification time, which Samsung Gallery uses as the date of a video. Google Play restricts this permission. |
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` | all functions | Android grants the next one only together with them. |
| `ACCESS_MEDIA_LOCATION` | all functions | Without it Android removes the location from what the app reads: files that have one would look as if they had none, and copies of them would lose it. |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Geo | Map tiles (OpenStreetMap) of the manual location picker. `ACCESS_NETWORK_STATE` comes from a MediaPipe dependency. |

The app's own code sends no file and no metadata anywhere; the only network traffic is map tiles
while the Geo map is open. MediaPipe (used by Geo and Duplicates to compare how files look) would by default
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
and cover all four functions and the shared write. For the duplicate finder that is the image
hashes, the matching rules, the grouping and the EXIF date reader; the scan itself and the screens
are not covered.

| Component | Version | Notes |
|---|---|---|
| Android Gradle Plugin | 9.5.3 | Kotlin is compiled by the plugin itself (built-in Kotlin); there is no separate `kotlin-android` plugin |
| Kotlin + Compose compiler | 2.5.0 | set by the `org.jetbrains.kotlin.plugin.compose` plugin version |
| compileSdk / targetSdk / minSdk | 37.1 / 35 / 36 | compileSdk is required by the Compose libraries; raising targetSdk changes how the system treats the app and needs a check on a phone |
| Compose BOM | 2026.12.00 | ui and foundation 1.13.1, material3 1.5.0 |
| core-ktx, activity-compose, lifecycle, navigation-compose | 1.20.0, 1.13.1, 2.11.1, 2.10.2 | |
| exifinterface | 1.4.2 | |
| kotlinx-coroutines | 1.11.0 | |
| MediaPipe tasks-vision | 1.5.0 | LiteRT's Java API is excluded, see [Permissions and network](#permissions-and-network) |
| Coil | 3.7.0 | package `coil3`; no network module, the app only shows files of the phone |
| osmdroid | 6.1.20 | |

The APK carries MediaPipe's native library for **arm64-v8a** only (current phones); it does not
install on a 32-bit device or an x86 emulator. Add other architectures to `abiFilters` in
`app/build.gradle.kts` (7-15 MB each). Code shrinking (R8) is off: MediaPipe and osmdroid ship no
rules for it, and hand-written ones would have to be proven on a device. A debug APK is
about 109 MB: from Android 9 on the build stores the code (75 MB) uncompressed, so that the phone
runs it straight from the APK. LiteRT's native runtime that MediaPipe 1.x needs takes 12 MB.

The image model used by Geo and Duplicates, `app/src/main/assets/models/mobilenet_v3_large.tflite` (10.9 MB,
Apache 2.0), comes from
`https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_large/float32/1/mobilenet_v3_large.tflite`.

## Project layout

```
app/src/main/java/pl/przeor/photocleaner/
├─ PhotoCleanerApp.kt          Application: AppContainer, app-wide image loader
├─ MainActivity.kt
├─ di/
│  └─ AppContainer.kt          hand-rolled DI: SafeWriter, SettingsStore
├─ files/                      the files in the phone's storage, for all functions
│  ├─ PhoneFolder.kt           the picked folder: its path, its name on screen, what is in it, renaming a file
│  ├─ MediaTypes.kt            what is a photo and what a video, by the ending of the name
│  ├─ StorageAccess.kt         the permissions
│  ├─ MediaLibrary.kt          a file's address in MediaStore, whether it is in the Trash, having it indexed again
│  ├─ SafeWriter.kt            every change to a photo or a video, and its undo
│  ├─ FileTimes.kt             a file's modification time
│  └─ Parallel.kt              reading several files at once
├─ vision/                     how alike two pictures look, for Duplicates and Geo - see docs/geo.md
├─ ui/
│  ├─ start/AccessGate.kt      asks for the permissions before anything else
│  ├─ start/StartScreen.kt     the start screen: the folder and the choice between the four functions
│  ├─ navigation/AppNavGraph.kt
│  ├─ home/                    Duplicates: HomeScreen, HomeViewModel
│  ├─ results/                 Duplicates: ResultsScreen, ResultsViewModel, GroupCard, FilterSheet
│  ├─ common/                  FolderPicker, ProgressDialog, Format
│  └─ theme/Theme.kt
├─ analysis/                   Duplicates
│  ├─ ImageHasher.kt           aHash / dHash / pHash / HSV histogram, area-average resampler, DCT
│  ├─ Similarity.kt            Hamming, histogram intersection, haversine
│  ├─ FeatureExtractor.kt      decode small bitmap → HashResult + EXIF → ImageFeatures
│  ├─ DuplicateGrouper.kt      puts photos with the best one they match, under MatchSettings (cancellable)
│  ├─ MatchSettings.kt         filter model + presets + chip labels
│  ├─ EditedPhoto.kt           photos edited in Lightroom (_lr) and their originals in _raw
│  └─ Model.kt                 ImageFeatures, DuplicateGroup
├─ data/                       Duplicates
│  ├─ media/ExifReader.kt      GPS + DateTimeOriginal
│  └─ prefs/SettingsStore.kt   the folder of all functions, recursive flag, MatchSettings persistence
├─ processing/ScanEngine.kt    Duplicates: scan orchestration + ScanState (Idle/Running/Done/Error)
├─ geo/                        Geo - see docs/geo.md
│  ├─ GeoFinderViewModel.kt, FixOperations.kt, ReviewCounts.kt, UiState.kt
│  ├─ meta/  model/  scan/  vision/
│  └─ ui/                      GeoFinderApp (root), ReviewScreen, LocationPicker, FullScreenViewer
├─ timeline/                   Timeline - see docs/timeline.md
│  ├─ TimelineViewModel.kt, UiState.kt
│  ├─ meta/  model/  scan/
│  └─ ui/                      TimelineApp (root), TimelineGrid, dialogs
└─ thumbnails/                 Thumbnails - see docs/thumbnails.md
```

---

## Duplicates

### Screens

**Duplicates home**
- The folder chosen on the start screen, and an "Include subfolders" toggle.
- **Start scan** → progress with the number of photos done and of unreadable files, and a Cancel button.
- A picked folder that cannot be listed ends the scan with an error. Subfolders that cannot be listed are left out, and the finished scan says how many: their photos were not compared with anything.
- When the scan finishes the app jumps to the results screen automatically.

**Duplicates**
- Summary bar: number of groups, photos involved, reclaimable bytes, and chips showing the active matching rules.
- Below it, for as long as the results are shown, a note with the number of subfolders the scan could not read (when there were any).
- One card per group, best photo first (highest resolution, then largest file). Thumbnails show resolution, size, date and a GPS marker.
- Tap a photo to open it full screen (`PhotoViewer`): swipe through the photos of its group, each with its
  path and name, resolution, size and date.
- **A photo edited in Lightroom cannot be deleted** (`analysis/EditedPhoto.kt`): one with `_lr` in its name, the
  user's mark. It has a frame, in the group and full screen, there is no bin button, and it is not counted as
  reclaimable. The frame is green when the folder `_raw` next to the photo holds the original, a photo of the same
  name without `_lr` (`a.dng` or `a.jpg` for `a_lr.jpg`), and red when it does not. The original itself can be
  deleted like any other photo, and the frame turns red once the last one is gone (`a.dng` and `a.jpg` may both be there).
- **Move to Trash** in the viewer moves the photo on screen to the system Trash, after the
  system's own confirmation. Nothing is deleted outright: the photo can be restored from the gallery's bin until
  the system empties it. It leaves its group once MediaStore says that it is in the Trash;
  the other groups stay as they are.
- The Trash exists only in MediaStore, so the photo is looked up there by the path of its file and by nothing
  else (`MediaLibrary.uriOf`). A photo the media library does not have at that path is not moved, and the screen
  says so. It is never looked up by name and size: among duplicates that finds the copy in another folder. The
  media library failing, or giving no answer at all, is reported as that, not as a photo it does not have.
- **Filters** (⚙ tune icon) open a bottom sheet – see below. Groups recompute live while you drag.

---

### Design: where does the algorithm selector belong?

**On the results screen, not the home screen.** The work is split into two phases:

| Phase | Cost | Depends on filters? | Where |
|---|---|---|---|
| **Feature extraction** – decode, aHash, dHash, pHash, colour histogram, look, EXIF GPS + time | expensive (I/O + decode per photo) | **No** – everything is always computed | `ScanEngine` / `FeatureExtractor`, kept in memory until the next scan or until Duplicates is left |
| **Matching** – compare the best photo with all others, then the best of those left, and so on | in memory, no photo is read again (only the names in the `_raw` folders when there are edited photos) | **Yes** | `DuplicateGrouper` and `EditedPhoto`, re‑run on every filter change |

Because extraction never depends on which algorithm you choose, all fingerprints are computed once per scan and the
filters only affect the second step. The user can therefore flip algorithms, drag thresholds or toggle GPS/time on the
results screen and see the groups change with no rescan. With Look on and thousands of photos that can take seconds. The home screen stays minimal.

---

### Matching algorithms (all computed, individually switchable)

| Rule | What it does | Default |
|---|---|---|
| **pHash** (perceptual) | 32×32 grayscale → 2‑D DCT → 8×8 low frequencies → bits vs. median. Robust to resizing, compression, small edits. | on, ≥ 81 % (at most 12 of 64 bits differ) |
| **dHash** (difference) | 9×8 grayscale, bit = left < right neighbour. Encodes gradients; fast, good for bursts. | on, ≥ 81 % (12 bits) |
| **aHash** (average) | 8×8 grayscale, bit = pixel > mean. Loose; finds more incl. false positives. | off, ≥ 88 % (8 bits) |
| **Colour histogram** | 8 hue × 4 sat × 4 val bins, histogram intersection. Same scene, different framing. | off, ≥ 85 % |
| **Look** (`vision/VisualSimilarity`) | Geo's “by look”, see [docs/geo.md](docs/geo.md): a neural model together with colours, where they are, and edges. Finds a retake with a moved frame. Similar views may match too, so it is best used with the time window. Without the model, should it not load, the rest is used alone. | off, ≥ 70 % |
| Require all to agree | AND instead of OR across the enabled visual rules. | off |
| **GPS proximity** | Haversine distance between EXIF positions must be ≤ N metres. Option to skip when a photo has no GPS. | off, 100 m |
| **Time window** | Photos must be taken within N minutes (EXIF, else file date). Checked before the visual rules → big speed‑up on large libraries. | off, 10 min |

Presets **Strict / Balanced / Loose** set the visual rules in one tap; GPS and time settings are kept.
Every visual rule has the same slider, how alike the photos have to be: to the right is stricter.
Look is on only in Loose. aHash is on in none: at 12 bits it took 37 of the 351 pairs of different photos below for the same.

Every photo of a group matches the best one there. One that matches only another copy is left for a later group, or
for none, so a walk with a photo every few minutes does not become one group.

Sanity check of the hash design (Python port of the same code, synthetic scenes): identical → 0 bits,
resized+recompressed → 1–2, hand‑held burst shifts → 8–16, unrelated scenes → 24–40. So the default 12 separates
well, and the colour histogram (0.90 for shifted shots vs. 0.05–0.17 unrelated) is what rescues looser framing in the
Loose preset.

The same for the look, with the app's own code and model on 27 real photos, each reframed in seven ways (moved by 3, 6 and 10 %,
turned, zoomed, brighter, a bit of everything): the default hashes find 126 of the 189 reframed photos, the look at 70 % finds
188 (176 without the model), and neither takes any of the 351 pairs of different photos for the same. Real retakes, with people moving, are harder.

---

#### Scan pipeline (`ScanEngine.runScan`)
1. `PhoneFolder.list` lists the files, and the images among them are taken. The picked folder failing fails
   the scan (`ScanState.Error`); a subfolder that cannot be listed is left out and counted
   (`ScanState.Done.unreadableFolders`). Hidden names are skipped, and with them the photos in the system Trash.
2. `min(cores, 6)` worker coroutines run `FeatureExtractor` on every file. Nothing is remembered between scans:
   each one reads all the files.
3. Progress (`ScanState.Running`) is published after every image; `ScanState.Done` carries the feature list.
4. `ResultsViewModel` combines that list with the debounced `MatchSettings` and runs `DuplicateGrouper`
   with `mapLatest`, so dragging a slider cancels stale computations.

---

---

### Notes & limitations

- **Orientation:** hashes are computed on the stored pixels, ignoring EXIF rotation. Shots from the same burst share
  orientation so this rarely matters; thumbnails (Coil) are shown correctly rotated.
- **Scale:** pairwise matching is O(n²) with tiny constants – ~10 k photos group in well under a second on
  hashes alone; the look is by far the slowest rule. The time window leaves it few pairs to compare.
- **Scan time:** the neural model takes one photo at a time, so it adds its few milliseconds for each to the scan.
- **Background execution:** a scan goes on while another app is on screen, but Android may end the app meanwhile.
  Stay in the app during a long one.

### Ideas for later
- BK‑tree / multi‑index hashing to make hash matching sub‑quadratic without the time filter.
- Exact‑duplicate short‑cut via file size + SHA‑1 before hashing.
