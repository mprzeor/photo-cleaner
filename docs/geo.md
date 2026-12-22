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
metadata in place.

## How it works

1. **Choose folder** – the system folder picker (Storage Access Framework). The grant is
   remembered between runs; the app needs no access to the whole storage.
2. **Scan folder** – the app lists the media files in the picked folder and in all its
   subfolders, however deep. Hidden folders (the name starts with a dot, e.g. `.thumbnails`) are
   not searched; a subfolder that cannot be read is left out and counted in the summary. A folder
   its provider is still loading (a cloud drive then answers at once with the part of the listing
   it already has) is not taken for the whole: the app asks for it again until the listing is
   complete, for at most 30 seconds from the first question – the time the provider takes over
   its answers counts too (`di/FolderListing`). A folder that did not load in that time, or whose
   listing came with a provider error, counts as one that cannot be read – not as a folder with
   fewer files. A scan the user cancels (and diagnostics cut short by a change of folder or a new
   scan) then stops asking and waiting: cancellation is checked before each folder, before each
   question to the provider and before each wait. A folder or a file the provider shows in two
   places counts once. A new scan first releases the results of the previous one (the files with
   their visual signatures), so that two sets are not held in memory at once. From each file the
   app reads the GPS position and the capture date (EXIF for photos, MP4 metadata for videos).
   The position `0, 0` is treated as none. A file whose metadata could not be read (it did not
   open, the storage failed) is not the same as a file without a position: it is not known
   whether it has one. Such a file does not go into the queue – a write could replace a position
   nobody has seen – and is not proposed as a source; the summary says how many there were.
   The same goes for a file that could only be read in a way in which Android may hide the
   position: a read-only open of a file on the phone's own storage (from Android 10), when
   neither opening the original through MediaStore nor opening it for reading and writing
   worked. If such a read found no position (or found `0, 0`), it is not known whether the file
   has none – so it does not go into the queue either and is counted separately in the summary,
   with a hint on what to do (`MediaAccess.showsPosition`). A real position read this way is
   taken as usual, and a file of a cloud provider that offers read-only access alone is read as
   before.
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
see [Network access](#network-access)). Both get the same thumbnail (the document provider's
preview, if need be the decoded image or the video frame at 10 % of the length), no larger than
512 px.

### Engine 1 – neural model (MediaPipe Image Embedder)

The thumbnail is turned into an embedding vector (1280 numbers) by the **MobileNet V3 large**
model, run by `com.google.mediapipe:tasks-vision`. The vectors of two photos of the same kind of
scene – the same façade, the same kitchen, the same beach, people in the same clothes – have a
high cosine similarity even with different colours and framing, which the classic descriptors
cannot do.

* MediaPipe 1.x requires Android 9 (API 28). The app still installs on Android 8 (the manifest
  overrides that requirement), but there the model is not loaded at all
  (`SemanticEmbedder.MIN_SDK`) and only engine 2 works. When the model does not work – for this
  or another reason – the scan summary shows "neural model unavailable – colors and layout only".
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
  app falls back to engine 2 alone without an error; the summary and the description of a
  proposal show it.
* The **"Look diagnostics"** button on the first Geo screen analyses a sample of files (up to
  6 photos and 2 videos) exactly as the scan does and prints: whether the model loaded and how
  long that took, where the preview of each file came from (provider thumbnail, ImageDecoder,
  video frame; on Android 8, which has no ImageDecoder – BitmapFactory) and how long that took,
  and for each pair the raw cosine of the embeddings, the model's score after rescaling, the
  classic score and the combined one. The text can be selected and copied – it is the data for
  tuning the thresholds.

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
similar files, the threshold only decides the marking. The review screen shows the combined
score and, separately, the score of the model and of the classic descriptors.

Limitations: MobileNet embeddings describe the *kind* of scene, not the identity of an object –
another church in a similar style gets a high score too, and the same place at night and by day
a lower one. That is why the review screen always shows both previews and the percentage, and
the user decides. A signature takes about 7 kB per file; the visual analysis phase makes the
scan longer (tens of milliseconds per photo, more for a video; the model computes one file at a
time) and is skipped when the folder has nothing to fix. Files that cannot be previewed simply
take no part in this level.

## Reading the location and permissions

From Android 10 the system **hides (redacts) the location** in files handed to apps without the
`ACCESS_MEDIA_LOCATION` permission, and from Android 12 this also applies to files opened
read-only through a folder pick (SAF). Without the permission every file looks as if it had no
GPS. That is why the app:

* asks on the first scan for access to photos and videos and to the location in media (the first
  Geo screen shows the state of the permission and lets you grant it);
* reads the metadata three ways, in this order: the original through MediaStore (needs the
  permission), an open through SAF in `rw` mode (bypasses the redacting layer), a plain `r` open;
* has a **"GPS read diagnostics"** button that shows, for a few files, what each way sees.
  The report of these diagnostics and of "Look diagnostics" belongs to the folder they were run
  for: picking another folder or starting a scan cuts them short, and a report that would arrive
  late is not shown.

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
    The old `moov` belongs to the write as a whole, although only the four bytes of its type
    change. An undo makes it the header the video is played from again, so it is copied before
    the write, checked before an undo and restored by the undo. If only the type belonged to the
    write, whatever another program did to the rest of the old header in the meantime would
    come back after the undo as the video's header.

  Fragmented files (`moof`) in this last layout are refused – their `moov` must stand before the
  fragments. Also refused is a file whose last atom has size 0 in its header, meaning "to the
  end of the file" (some recorders write `mdat` that way), when the new `moov` would go after
  it: it would become part of that atom and no player would find it. When the new `moov` goes
  before such an atom, or `free` absorbs the change, the write works as usual.

A position pointed by hand (**Set on map**) is written the same way: to a photo as the EXIF
latitude and longitude tags, to a video as the `©xyz` atom.

Right before the write the app reads the position from the file itself – through the same open
for reading and writing the write will go through, so nothing is removed from it. If the file
has a real position the scan did not know about (it got the file with the location zeroed, or
the read failed), the write is refused with a message that asks to scan the folder again:
otherwise a real position would be replaced before anyone saw it. In a video all the `©xyz`
atoms the write removes are checked (`Mp4GpsWriter.positionHeld`), not only the first one: an
empty or zero atom does not hide a real position in the next one. A position stored another way
– under the QuickTime key `com.apple.quicktime.location.ISO6709` – is not touched by the write,
so it is not checked.

The line below the proposals says what **Match** will write. For a video it shows the position
as the video will keep it (four decimal places, no altitude), not the position of the source
photo. When the position would round to `0, 0` in the video, the line explains it and **Match**
is disabled – another proposal or the map remains.

None of the operations moves or renames files.

**File modification time.** The write itself sets the file's system modification time to the
current moment. Galleries date videos by it (Samsung Gallery), and photos without a date of
their own, so a file that only received a position would jump to "today" – also one whose date
Timeline corrected earlier. That is why the app reads the file's modification time right before
the write (`FileTimes.modified`) and sets it back after the write – once the file is closed
(`FixOperations.keepModified`). After an undo the file is byte for byte as before the write and
gets the same time. There are two exceptions. One is an undo that was cut short earlier and
completed without this screen (for example by Timeline before a write of its own): since then
something may have been written to the file that set a time of its own, so the app leaves it
alone. The other is a video another program wrote to after the position went in: an undo puts
back only what the write changed (see Undo below), so the file is then not the one that had the
old time. The app tells by the file's modification time, which is no longer the one the write
left, and leaves the time as the undo set it. It looks at the time again at every attempt until
an undo has taken the commit mark away, which it does right before it writes
(`FixOperations.Written.leftAlone`): an attempt that failed because the card was out decides
nothing for the next one. After that the undo may have changed the time itself, so the answer it
started with stands. What another program writes to the video between an undo that failed
halfway and the next attempt is therefore not seen in the file's time.

This works as in Timeline: the file must lie on the device's storage or on a card (it has a
plain path), and the app must have all-files access, which is granted from the Timeline screen.
Without it the modification time stays as the write set it, and this is not reported for every
file. When the app had something to restore and failed, the result line says so. The time is
not restored by a write that failed and was taken back, nor by the repair of an interrupted
write on start: the file is then as it was before, but with the time of that operation.

Duplicates tells a changed file by its size and modification time, and a position write may
leave the size as it was. So Geo has Duplicates drop the file's row from its cache
(`ScanEngine.forget`), and the next scan reads the file afresh. This is done inside the write
and the undo, before the time is given back: done afterwards, it would be skipped when the app
is closed in between, and the old row would then pass for the file for good. When the row
cannot be dropped, the time is not given back, and the result line says that it could not be
kept. A Duplicates scan that is running at that moment may have read the file before the write;
it puts nothing of that file into its cache. Other programs that notice a change by the
modification time (some backup tools) may miss it.

### Write safety and undo

Every write can be reversed and is checked:

1. **A copy before the write.** Before the file is touched, the app puts away everything needed
   to restore it: for a photo a whole copy of the original, for a video the original bytes of
   the parts that will change (the `moov` atom and possibly the end of the file – never the
   video data). The copies lie in the app's private folder, which does not go into the cloud
   backup.
   Beside the copy the app puts away what the write is to leave in the file (the new version of
   the photo, or the new bytes of the video's changed parts), and a seal: the sizes and SHA-256
   digests of both. For a video the seal also holds what the video can be recognised by later:
   the digest of a sample of what the write does not touch (`di/ContentSample`) and the range of
   sizes the file can have during the write. The entry's record says that the entry has a seal,
   so an entry that lost it is damaged – not "of the old kind".
   A photo is compared with the copy of the original once more right before it is written over:
   making the new version takes a while, and the app's lock does not hold other programs off.
   When the file changed in that time, nothing is written – neither the new version nor the
   copy, which would take back someone else's change – and the message asks to try again.
2. **A check after the write.** The file is read back and compared byte by byte with what was
   to be written; in a video the written position is read as well.
3. **Rollback on failure.** When the write or the check fails, the original is restored at
   once, and the error message says that the file is as it was before.
4. **Rollback after an interruption.** When the app is killed during a write, or the restore
   fails too, the copy stays. On the next run the app restores the original by itself – right at
   start, before any function opens (`di/StartupRecovery`) – and says so on the first Geo
   screen; it does the same before the next write to that file.
   Of several unfinished writes of one file the latest is taken back first, because each copy
   holds the file as its write found it; when that fails, the earlier ones wait for the next
   start. They also wait when the later write was taken back but its copy cannot be removed: on
   the next start it will be taken back once more, so the earlier one, restored today, would
   then be written over.

   **When the store of copies itself cannot be read.** A complete copy of an unfinished write is
   not deleted even when its record (which file it belongs to) cannot be read; the app says so.
   It tells two cases apart. A record that is damaged for good, or gone, says nothing and holds
   nobody up: the copy stays and is reported on every start. A record that cannot be read *right now* (a
   read error) may belong to any file, so until it can be read no write – of a position or of a
   date – is made, and earlier unfinished writes wait with it (later ones are taken back as
   usual). The same goes when the whole folder of copies cannot be listed: it is then not taken
   for empty, the start-up repair touches nothing, and writes are refused with a message.

   **What is checked before a restore.** First, whether what was put away is still the same
   (the seal). The copy of the original and the new version are judged separately: when one is
   damaged, the other may be the only whole one. Second, whether the file is still the one the
   write was made to. A photo is compared with both whole versions: each of its bytes must be a
   byte of the original or of the new version, and its length must lie between their lengths –
   that is what a file looks like after a write cut short at any point. Of a video the app has
   only the changed parts, and two videos can have the same bytes in them (in the extreme case
   four bytes of the header change). So the video must also have the same sample of the rest of
   its content and a size within the range put down, and only then are the parts themselves
   checked.

   **What happens when something does not match.** Nothing that could still repair the file is
   thrown away:
   * the file was replaced by another one – it is left untouched, the write is given up;
   * a photo, one of the two versions damaged – if the file already is, as a whole, the version
     that survived, there is nothing to do (the original: the write did not begin; the new
     version: the write was completed and stays). A half-written photo cannot then be told from
     another file, so nothing is written to it and the write is given up;
   * a video, the copy of the original parts damaged and the new parts whole – the sample says
     that it is this video, so the write is **completed** (the video gets the position), because
     only then is it whole again; the app says so;
   * a video, the new parts damaged and the copy of the original ones whole – the video is
     restored from the copy alone;
   * a video, both damaged, or the seal – nothing is written.

   A photo write that was given up: the copy of the original (or what is left of it – the
   message says which) is set aside where the user will find it; when the copy of the original
   is damaged, the new version of the photo is set aside too (`rewritten_<name>`): whole, it
   may be the only whole copy, and damaged itself, it may still hold what neither the copy nor
   the half-written file has – the message says which of the two it is. The place is
   `Pictures/PhotoCleaner recovered` (Gallery and any file manager; on Android 9 and earlier the
   app's own `recovered` folder) – details in `docs/timeline.md`, code in `di/RecoveredFiles`.
   When they cannot be set aside there, they stay in the app until the next start. A video write
   that was given up: the saved parts are of no use to the user by themselves, but they may be
   the only trace of the original header, so they are not deleted – the entry goes into
   quarantine in the app's private folder (it stays on disk, is no longer an unfinished write
   and blocks nothing; the 20 newest are kept, and besides them every one that has lost its copy
   of the original: the new version in it may be the only whole photo). An entry of a photo goes
   there too when the write was given up but the entry cannot be removed: left as it was, it
   would be given up again on every start and before every write, each time with another copy for
   the user. When it cannot even be put in quarantine, the write stays unfinished and the earlier ones wait; the
   message still says where the copies are.

   **A file deleted after an interrupted write.** A file that cannot be opened is as a rule only
   out of reach for now – the card is out, the provider does not answer – and its copy waits for
   the next start. The write is given up only when the provider says outright that the file is
   not there and the folder the file was opened through answers – the same rule as in Timeline
   (`timeline/io/Presence`). The copy of a photo's original is then set aside as for a file
   replaced by another one, because it may be the only whole copy. The saved parts of a video
   are removed: without the video they can repair nothing any more. Earlier such a write waited
   forever – the copy stayed in the app's private folder and the same message came back on
   every start.

   Copies put away by an earlier version of the app have neither a seal nor a new version and
   are restored as before; they are recognised by a record without a format number. Format 2
   has a seal, but that version of the app deleted the copy of the original first when it
   removed an entry; what that means for a missing copy is described below.

   **The commit mark and the sweep.** A write is finished only when its mark lies in the folder
   of copies. If the mark cannot be put down (the storage is full), the write is taken back at
   once, and the message says that the file is as it was before – without this the app would
   report an error, leave the new position in the file and quietly take it back on the next
   start. Only a regular file is a mark, and the write, the list of unfinished writes and the
   sweep all read it the same way: anything else under that name means that the mark could not
   be put down, and the write – when it could not be taken back either – remains unfinished and
   its copy will not be swept. The sweep of unneeded copies on start decides from a single read
   of the folder, without reading the records, and removes the copy of a finished write before
   its mark. When the copy cannot be removed, everything else stays: the mark (without it the
   finished write would look interrupted) and the seal (without it the entry would look
   uncheckable). This holds for every removal of an entry, not only the sweep.
   The copy is not deleted outright: first it goes back, in one step, under the name it had
   before the entry was armed, then the seal goes, and only then the rest. This way an entry
   that is being removed never looks like an entry whose copy has gone missing (below) –
   killing the app at that moment does not make the next start settle once more a write that
   was already settled. For the same reason the copy under its earlier name goes last, and stays
   for as long as anything else of the entry cannot be removed. An entry whose copy has gone
   missing has nothing to put back under the earlier name, so an empty file is put there
   instead; while that cannot be done, or its seal cannot be removed, it is the
   unfinished write it was, the removal says that it failed, and the next write to the file is
   refused – unless the write was given up and the entry is in quarantine.

   **A copy of the original that has gone missing.** An entry that was armed and no longer has
   the copy of the original is still an unfinished write. It is known by its seal, or, when the
   seal has gone missing too, by the new version, which is never there without the copy: before
   the entry is armed, and while it is being removed, the copy is there under its other name.
   The file may be half-written, and what lies beside the copy may be the only thing that can
   repair it.
   Earlier such an entry stopped counting, and the sweep on start deleted the rest – including
   the whole new version of a photo. Now it is treated like an entry with a damaged copy: a
   photo that already is the new version as a whole stays; for a half-written photo the new
   version – or, when that is damaged too, what is left of it – is set aside as
   `rewritten_<name>`, and the message says that the copy of the original is gone; a video is
   completed from the new parts, provided the sample confirms that
   it is this video. Without the seal nothing vouches for the new version: a photo is set aside
   as what is left of it, and the entry of a video goes into quarantine. Until it is settled nothing is written to the file. A finished (verified)
   write whose copy has gone missing needs nothing – it only loses the possibility of an undo –
   and is swept.
   It is different when the entry comes from a version of the app that deleted the copy first
   (format 2, `BackupStore.Entry.lossIsCertain`). If that version was closed while it was
   removing the entry of a write that had been undone, what it left looks just the same.
   Completing the write would put back into a video a position the user had taken out, and
   setting the new version of a photo aside would show it in the gallery. So neither is done:
   the entry goes into quarantine, the file is left untouched, and the message asks to check it.
   A photo that already is the new version as a whole stays, as above.
   When the record has gone missing as well, nobody can tell which file the entry is about, so
   there is nothing to settle – but what is left of it stays and is reported, like a copy whose
   record cannot be read: the new version in it may be the only whole photo. When not even that
   is left, only the seal, the entry is swept.
   When the copy of a write cannot be removed after the write was taken back, the next write to
   that file is refused – otherwise the next start would take the "unfinished" write back once
   more, over what is written now.
5. **Undo.** The last write can be taken back with the **Undo** button beside the result
   message (on the review screen and on the summary screen) – the file returns byte for byte to
   the state before the write, and the app shows it again. Undo covers only the last write and
   disappears after **Skip**, after the next write and after the app is restarted. Before an
   undo the app checks whether the file still holds what the write left (the size and SHA-256
   digest of the written parts: the whole photo, or the changed parts of the video). If
   something changed it since – for example a date set in Timeline – the undo is refused, the
   file is left untouched, and the button disappears: the old bytes would overwrite that
   change. The seal of the copy is checked too: with a damaged copy the undo is refused, the
   write stays finished, and the button disappears – another try would find the same damaged
   copy (`undoStillPossibleAfter`). The copy kept for Undo takes room in the private folder for
   the original and for the new version of the photo.
   In a video a change outside the written parts (that is, outside the `moov` atom, for example
   in the text of another atom) does not matter as long as the video keeps its size: the undo
   restores only what the write changed, and that change stays. A video that grew or shrank is
   refused. The written parts also include the old header left
   as `free` when the new one went to the end of the file: a change in it means a refusal,
   because the undo would make it the video's header. The sample the video is recognised by is
   then taken afresh – from the file the undo starts from – so that an undo cut short halfway
   can be completed on the next start.
   An undo that failed halfway leaves the **Undo** button. Pressing it again first settles the
   unfinished writes of this file – and that unfinished write is this very undo – so the file
   returns to the state before the write and the app reports a successful undo (earlier it
   reported the error "the file was changed", although the undo had worked). If the copy of the
   original turned out to be damaged and the write was completed instead, the message says that
   the position stayed in the file.
   What became of an interrupted undo is remembered for that particular write for as long as
   the app runs (`SafeWriter.undoOutcome`) – whoever completed it. Timeline can do that before
   a write of its own to the file, while the Geo screen is closed; on return **Undo** reports a
   successful undo at once, without opening the file (earlier it ended with the error "the copy
   is gone", and the button stayed for good). When an undo can no longer succeed – the write
   was completed instead of taken back, the file was replaced by another one or deleted, or the
   copy is gone – the message says so and the button disappears.
6. **Pending writes – both ways.** Timeline writes to the same files. If it left something
   unfinished on a file (a whole-file save or an interrupted in-place write), Geo settles it
   before its own write and before an undo. Likewise Timeline, before it changes a date or
   takes a change back, puts the file back after a position write Geo could neither complete
   nor take back (`timeline/PendingWrites.finish`, `geo/GeoBackups`) – otherwise the copy of
   the original would wait in Geo and overwrite, on the next start, the change made in
   Timeline. The file is recognised whichever picked folder it is opened through
   (`di/DocumentKey`): the same photo opened through `DCIM` and through `DCIM/Camera` has two
   different addresses, and a file of the Documents folder even has two ids at the storage
   provider (`home:…` and `primary:Documents/…`). When settling fails, nothing is written.
7. **One write at a time.** Every write, undo and start-up repair – in Geo and in Timeline –
   runs under one lock (`di/MediaWrites`), so a write started in one function will not meet a
   write of the other one on the same file.
8. **A scan does not keep a file read during a write.** Scans do not write, but they keep what
   they read: in the list on screen or in a cache for next time. The Duplicates scan runs in
   the background also while Geo or Timeline is on screen, and their scans go on after a switch
   to another function. A file read at the moment it is being written is half old and half new:
   it may look unreadable, or like a file without a position or a date. That is why every read
   of a file in a scan – the metadata and the visual signature in Geo, the metadata in
   Timeline, the image features in Duplicates – goes through `MediaWrites.reading`. The read
   first waits for a write in progress, then runs without the lock (scans read several files at
   once and a write cannot wait for them), and when any write began while it ran, its result –
   an error included – is thrown away and the read is done again. A read that ran into a write
   twice is done the third time with writes held off. Every write counts, whatever the file:
   writes are rare and short, and repeating a read is cheap.

Even with these safeguards it is worth backing the folder up before use on important
collections: they are verified by unit tests with a simulated failure, not on real devices, and
they do not protect against a failure of the storage itself.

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

The unit tests of Geo (name matching, the choice of proposals, walking the subfolder tree,
signatures and visual similarity on synthetic images, parsers, the GPS write to MP4, the GPS
write to EXIF with the real `exifinterface` library on the JPEG and PNG files in
`app/src/test/resources/exif/`, the safe write with a simulated failure halfway, a damaged or
missing copy of the original, a damaged new version, a lost seal, a replaced file, an unreadable
record and folder of copies, quarantine and undo, a read during a write, scan cancellation, the
layout of the previews, the review counters, the text of the write preview) run together with
the rest:

```bash
./gradlew testDebugUnitTest
```
