# Geo

The **Geo** function of PhotoCleaner – a separate project, GeoFinder, until the apps were merged.
Code: `app/src/main/java/pl/przeor/photocleaner/geo/`, tests:
`app/src/test/java/pl/przeor/photocleaner/geo/`. The build and the library versions are described
in the [README](../README.md).

In the picked folder **and all its subfolders** it finds photos and videos **without a location**
(or with the position `0, 0`) and fills the GPS position in from a similar file of the same folder
tree. **Only the GPS position** is copied – the capture date and the rest of the file's metadata
are not changed. For each file the user gets two independent lists of proposals – up to **four by
name and time** and up to **four by look** – and decides: **Match** (copy the position from the
proposal), **Set on map** (point the position by hand on a map) or **Skip**.

Button names and labels are given here as they appear on screen.

The way GPS is read and files are matched comes from the LightCleaner project; the difference is
that Geo assumes no layout of subfolders (such as `_lightroom` / `_raw`): the picked folder with
all its subfolders is one set of files. It moves nothing and renames nothing – it only changes
metadata.

## How it works

1. The folder is the one chosen on the app's start screen.
2. **Scan folder** – the app lists the media files in the picked folder and in all its
   subfolders, however deep. Hidden folders (the name starts with a dot, e.g. `.thumbnails`) are
   not searched; a subfolder that cannot be read is left out and counted in the summary. A new
   scan first releases the results of the previous one (the files with their visual signatures),
   so that two sets are not held in memory at once. From each file the app reads the GPS position
   and the capture date (EXIF for photos, MP4 metadata for videos). The position `0, 0` is treated
   as none. A file whose metadata could not be read is not the same as a file without a position:
   it is not known whether it has one. Such a file does not go into the queue – a write could
   replace a position nobody has seen – and is not proposed as a source; the summary says how many
   there were.
   The date serves only for matching by time and for display on the review screen: it is taken
   from the metadata and, when there is none, from the file name (`yyyyMMdd_HHmmss`). The app
   never writes it.
3. If at least one file needs fixing, the scanner computes in a second phase a **visual
   signature** of every file from its thumbnail (for a video – from the frame at 10 % of its
   length): an embedding from the MobileNet V3 neural model and classic descriptors of colours,
   layout and edges. Described below.
4. A file **to fix** is any file that lacks a GPS position (a missing date does not matter).
   For it the app puts together **two independent lists** of proposals from the files that
   **have a GPS position**, of up to 4 items each. Both the file to fix and a proposal may lie in
   any folder of the scanned tree – where a file lies does not affect the order of the proposals:

   **By name and time** – three levels, a better one always before a worse one:
   * **similar name** – the same name in another subfolder (a copy or an export of the same
     shot), the same stem with another extension (`.jpg` ↔ `.dng`, `.mp4` ↔ `.jpg`),
     the same beginning `yyyyMMdd_HHmmss` (`20240501_120000.jpg` ↔ `20240501_120000 (0).jpg`),
     the stem extended by a separator and a suffix (`IMG_1234.jpg` ↔ `IMG_1234 (1).jpg`, `IMG_1234-edited.jpg`);
   * **time ±30 s** – files taken at most 30 s before or after (the time from the metadata or
     from the file name; the modification time is not used);
   * **nearest in time** – the last resort, with no limit on the distance and with a clear warning.

   Within a level the same type (photo/video) comes first, then the closest name or the smallest
   time difference.

   **By look** – the four files most similar in look (the same place, scenery, building, room,
   people dressed the same), most similar first. **Date and name play no part here** – a file
   with a completely different (e.g. wrong) date, or with no date and no hint in its name, gets on
   this list as long as it looks similar. The list is always full, provided the useful files have
   a preview: items below 45 % similarity are shown as **weak similarity** (in red) rather than
   hidden, so a badly chosen threshold never leaves an empty list. The two lists are independent,
   so the same file can be on both – its chip then gets the note "also by look" /
   "also by name/time". Every proposal shows the percentage of visual similarity when both files
   have a thumbnail.
5. The **review screen** shows the file to fix and the selected proposal (preview, name, date,
   GPS, size) and two strips of proposals to switch between: by name and time, and by look.
   When one of the files on screen lies in a subfolder, both cards also show the file's folder
   (relative to the picked one; "main folder" is the picked folder), and the chip of a proposal
   from a folder other than that of the file to fix gets the note "folder: …". The full-screen
   view shows the whole path.
   The screen has no title bar and uses a smaller font than the rest of the app, to make the
   previews as large as possible. The two preview cards are arranged to show as much of the image
   as possible: portrait photos stand side by side (also on a phone held upright), landscape ones
   one above the other; the decision is made once the thumbnails are decoded, from their real
   proportions (`CompareLayout`), and until then a portrait photo is assumed.
   Tapping a preview opens the **full-screen view**: the first page is the file to fix, the
   following ones are all the proposals, so swiping compares the shots; a photo is zoomed with a
   pinch or a double tap, a video is played with a button, and a proposal can be selected
   without leaving the view. Below, it says exactly what will be written.
   * **Match** – copies the GPS position from the proposal to the file and moves on to the next
     one. The file's capture date is not changed, even if it is missing.
   * **Set on map** – opens a map to point the position by hand (described below) and writes it
     to the file.
   * **Skip** – the next file, no change.
   * **Finish** – ends the review and shows the summary. The system's Back gesture asks first and
     then leaves Geo, which ends the review too.
   * **Undo** – appears beside the result message after every write and takes it back: the file
     returns to the state before the write and is shown again (described in the section
     "Writing metadata").
   * A file with no proposal at all is shown too – with the preview alone and the buttons
     **Set on map** and **Skip** – and counted in the summary as "Without proposals".
   * Files in a format that cannot be written (HEIC, DNG, MKV…) are skipped automatically and
     counted in the summary.
6. **Summary**: how many files there were in the folder and its subfolders, how many subfolders
   were searched, how many files had no GPS, how many were fixed, skipped, left without
   proposals, and in a format that cannot be written.

## Visual similarity

The comparison is **computed entirely on the device**, needs no internet connection and consists
of two engines (the usage statistics the MediaPipe library sends by default are switched off –
see [Network access](#network-access)). Both get the same thumbnail (the one stored in the photo,
the photo decoded small, or the video frame at 10 % of the length), no larger than 512 px.

### Engine 1 – neural model (MediaPipe Image Embedder)

The thumbnail is turned into an embedding vector (1280 numbers) by the **MobileNet V3 large**
model, run by `com.google.mediapipe:tasks-vision`. The vectors of two photos of the same kind of
scene – the same façade, the same kitchen, the same beach, people in the same clothes – have a
high cosine similarity even with different colours and framing, which the classic descriptors
cannot do.

* The model file: `app/src/main/assets/models/mobilenet_v3_large.tflite` (10.9 MB, float32,
  input 224×224), downloaded from the official MediaPipe model zoo:
  `https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_large/float32/1/mobilenet_v3_large.tflite`
  (Apache 2.0 licence). A lighter alternative is `mobilenet_v3_small` (4.1 MB, 1024 numbers) – it
  is enough to replace the file and the constant `SemanticEmbedder.MODEL_ASSET`.
* Embeddings of networks of this kind are never orthogonal – even unrelated photos share a good
  deal of cosine. That is why the cosine is rescaled: `COSINE_FLOOR` = 0.45 means "unrelated",
  `COSINE_CEILING` = 0.90 "the same scene" (`VisualSimilarity`). These two constants are the
  place to tune on your own photos.
* When the model cannot be loaded (a missing file, an unsupported processor architecture), the
  app falls back to engine 2 alone without an error; the summary ("neural model unavailable –
  colors and layout only") and the description of a proposal show it.
* The **"Look diagnostics"** button on the first Geo screen analyses a sample of files (up to
  6 photos and 2 videos) exactly as the scan does and prints: whether the model loaded and how
  long that took, how long the preview of each file took,
  and for each pair the raw cosine of the embeddings, the model's score after rescaling, the
  classic score and the combined one. The text can be selected and copied – it is the data for
  tuning the thresholds. The screen is covered until the report is ready.

### Engine 2 – classic image descriptors

The thumbnail is turned into a 64×64 working image, and that into four descriptors
(`vision/SignatureExtractor`):

| descriptor | what it catches | comparison |
|---|---|---|
| HSV histogram (196 bins) + a profile of the hues alone | which colours are in the frame, wherever they are: the same room, the same clothes, the same vegetation or façade | histogram intersection |
| colour layout – mean Y/Cb/Cr in an 8×8 grid (luminance relative to the photo's mean) | where those colours are: sky above a meadow, a dark wardrobe on the left, a window on the right | mean difference (luminance and chrominance separately) |
| edge orientation histogram in a 4×4 grid | structure: the vertical lines of a building, the horizon, an interior versus nature | histogram intersection |
| 64-bit dHash | nearly identical frames (bursts, a re-export) | Hamming distance |

The classic score is a weighted sum (colours 35 %, layout 30 %, edges 20 %, structure 15 %).

### Combined score

When both files have an embedding: **55 % neural engine + 45 % classic engine**; otherwise the
classic engine alone. As a guide: unrelated photos come out around 10–35 %, the same place
photographed again 50–80 %, bursts and copies above 85 %. The limit of "weak similarity" on the
"by look" list is 45 % (`VisualSimilarity.THRESHOLD`); the list always shows the four most
similar files, the threshold only decides the marking. Duplicates uses the same score for its rule
**Look**, so a change of the model or of the weights changes both. The review screen shows the combined
score and, separately, the score of the model and of the classic descriptors.

Limitations: MobileNet embeddings describe the *kind* of scene, not the identity of an object –
another church in a similar style gets a high score too, and the same place at night and by day
a lower one. That is why the review screen always shows both previews and the percentage, and
the user decides. A signature takes about 7 kB per file; the visual analysis phase makes the
scan longer (tens of milliseconds per photo, more for a video; the model computes one file at a
time) and is skipped when the folder has nothing to fix. Files that cannot be previewed simply
take no part in this level.

## Reading the location

Android **hides (redacts) the location** in the files an app reads unless it has the
`ACCESS_MEDIA_LOCATION` permission: every file then looks as if it had no GPS. That is why the app
does not go past its first screen without it (see the [README](../README.md#permissions-and-network)).

The declaration of HEVC/HDR support (`res/xml/media_capabilities.xml`) keeps the system from
transcoding a video when only its metadata or a preview frame is read.

## Writing metadata

**Only the GPS position** is written. The capture date and the other tags of the target file
stay untouched – also when the file has no date and the proposal has one.

* **Photos (JPEG, PNG, WebP)** – through `androidx.exifinterface`. When the source is a photo,
  the position tags are copied literally: latitude, longitude and altitude, each with its
  reference (hemisphere, reference level). Nothing else from the source's GPS block is carried
  over. The camera's direction, speed, DOP and the method the position was found by describe
  that one shot, not the place, so the target file keeps its own. For the same reason the GPS
  time stamps (`GPSDateStamp`, `GPSTimeStamp`) are left out: they describe the moment the source
  file was taken, and no date of the target file is changed.
  When the source is a video, the position is written from the parsed values. After the write
  the file is read again and must give exactly the approved position (within about 10 cm,
  because EXIF keeps degrees, minutes and fractions of seconds). The position the user approved
  replaces what the file had in its position tags (`0, 0`, leftovers of another program, a
  different altitude), just as in a video. When the new position has no altitude, an altitude
  left in the file is removed: it was not measured at the new place, and the next scan would
  read it as part of this position and copy it on to other files. After the write both the
  place and the altitude (the same or none) are checked. `0, 0` in a file never passes for a
  written position, also when the approved one lies right next to it – and `0, 0` itself is not
  written as a position.
  HEIC/DNG can be read but not written (a limitation of the library).
* **Videos (MP4, MOV, 3GP)** – the way Android cameras do it: the `©xyz` atom (an ISO 6709
  string, e.g. `+52.2297+021.0122/`) in `moov/udta`. Only the `moov` atom is rewritten; the video
  data is neither re-encoded nor moved, and the headers with the date (`mvhd`, `tkhd`, `mdhd`)
  are not modified.
  The atom keeps the position to four decimal places (about 10 m) and without altitude. After
  the write the app shows and remembers the position as it went into the file
  (`Mp4GpsWriter.stored`), not the one that was asked for. A position that would round to
  `0, 0` – "no position" to the app – is refused before anything is written.
  Supported layouts:
  * `moov` at the end of the file – only the end of the file is rewritten;
  * `moov` before `mdat` with a `free` atom – the change in size is absorbed by `free`;
  * `moov` before `mdat` without `free` (typical of videos from messengers) – the new `moov` goes
    after the video data, and the old one is turned into a `free` atom. The video data stays in
    place, so the `stco`/`co64` tables remain correct; the file grows by the size of the old
    `moov` and is no longer "faststart" (which matters only for playback while downloading from
    the network).

  Fragmented files (`moof`) in this last layout are refused – their `moov` must stand before the
  fragments. Also refused is a file whose last atom has size 0 in its header, meaning "to the
  end of the file" (some recorders write `mdat` that way), when the new `moov` would go after
  it: it would become part of that atom and no player would find it. When the new `moov` goes
  before such an atom, or `free` absorbs the change, the write works as usual.

A position pointed by hand (**Set on map**) is written the same way: to a photo as the EXIF
latitude and longitude tags, to a video as the `©xyz` atom.

Right before the write the app reads the position from the file once more. If the file has a
real position the scan did not know about (another app added it since), the write is refused
with a message that asks to scan the folder again: otherwise a real position would be replaced
before anyone saw it. In a video all the `©xyz` atoms the write removes are checked
(`Mp4GpsWriter.positionHeld`), not only the first one: an empty or zero atom does not hide a
real position in the next one. A position stored another way – under the QuickTime key
`com.apple.quicktime.location.ISO6709` – is not touched by the write, so it is not checked.

The line below the proposals says what **Match** will write. For a video it shows the position
as the video will keep it (four decimal places, no altitude), not the position of the source
photo. When the position would round to `0, 0` in the video, the line explains it and **Match**
is disabled – another proposal or the map remains.

None of the operations moves or renames files.

**File modification time.** The file keeps the modification time it had, after a write and after
an undo. Galleries date videos by it (Samsung Gallery), and photos without a date of their own,
so a file that only received a position would otherwise jump to "today" – also one whose date
Timeline corrected earlier. When the time could not be set, the result line says so.

Programs that notice a change by the size and the modification time (some backup tools) may miss
a position write, because it can leave both as they were.

### Write safety and undo

Every write and every undo goes through `files/SafeWriter`, described in the
[README](../README.md#one-app-four-functions): the position goes into a copy of the file, which
then takes the file's place in one step. Whatever fails before that step, the file is as it was.

The **Undo** button beside the result message takes back the last write, and the app shows that
file again. It goes away with **Skip**, with a new scan and when Geo is left. When the undo is
refused because the file was changed since – for example edited in Gallery – the button goes away
too. When the storage failed, it can be pressed again.

It is still worth backing the folder up before use on important collections.

## Setting the position by hand on a map

The **Set on map** button on the review screen opens a full-screen OpenStreetMap map (the
`osmdroid` library, no API key):

* tapping the map places a pin, and its coordinates go into the **Latitude, longitude** field;
* coordinates can also be typed or pasted by hand, in decimal degrees, latitude first
  (`52.2297, 21.0122`, separator: a comma, a semicolon or a space) – the pin and the map then
  move to that place. The field is the single source of truth: exactly what it shows is
  written. The position `0, 0` is refused, because throughout the app it means no position;
* **Use this location** writes the position to the file and moves on to the next one,
  **Cancel** or the system Back returns to the review without a change;
* the map opens at the place of the selected proposal, and when the file has no proposal –
  where a position was last set by hand; with no hint at all it shows the whole world;
* a file with a position set by hand becomes at once a source of proposals for the next files,
  so after one photo of a series is marked the others get it as a proposal to **Match**.

Without an internet connection the map stays empty, but coordinates can still be typed in.

## Network access

Photos, videos and their metadata are not sent anywhere – the app's code makes no network calls
apart from the map. The app has the `INTERNET` permission for two reasons:

* **The map** – only map tiles are downloaded from the OpenStreetMap servers, which reveals the
  viewed area to those servers. The tiles are kept in the app's cache folder. This is the only
  place where the app is meant to use the network.
* **MediaPipe usage statistics (switched off)** – the MediaPipe library (`tasks-core`), which
  the semantic engine runs on, adds the `INTERNET` and `ACCESS_NETWORK_STATE` permissions by
  itself and by default sends usage statistics to Google: the package name and version of the
  app, the MediaPipe version, the task name, running times, the number of calls and error
  codes, and the transport layer (`datatransport`) adds device data (model, manufacturer,
  system version, language, country, carrier, network type). There are no images and no
  comparison results in this data.

  The app switches this off: `AndroidManifest.xml` removes the registration of the `cct`
  backend, which sends this data (`tools:node="remove"` on the `TransportBackendDiscovery`
  service). Without it the library rejects every event before it stores it or schedules an
  upload – logcat then shows the warning `Transport backend 'cct' is not registered` – and
  deletes the batches stored by earlier versions of the app. After the MediaPipe version is
  raised, check that the merged manifest still has no `CctBackendFactory` entry:

  ```bash
  aapt2 dump xmltree app/build/outputs/apk/debug/app-debug.apk --file AndroidManifest.xml | grep -i cct
  ```
* **LiteRT extras (left out)** – MediaPipe 1.x runs on the LiteRT runtime. Its native library is
  enough for the engine; LiteRT's Java interface (`litert-api`) is excluded in
  `app/build.gradle.kts`, because it would add model downloads through Google Play
  ("AI delivery"), WorkManager and four permissions (foreground service, wake lock, start on
  boot). After the MediaPipe version is raised, check the list of permissions as well:

  ```bash
  aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | grep uses-permission
  ```

## Tests

The unit tests of Geo (name matching, the choice of proposals, signatures and visual similarity
on synthetic images, parsers, the GPS write to MP4, the GPS write to EXIF with the real
`exifinterface` library on the JPEG and PNG files in `app/src/test/resources/exif/`, a write to a
file on disk and its undo, the layout of the previews, the review counters, the text of the
write preview) run together with the rest:

```bash
./gradlew testDebugUnitTest
```
