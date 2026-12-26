# Timeline

The **Timeline** function of PhotoCleaner – a separate project, Photo Timeline, until the apps
were merged. Code: `app/src/main/java/pl/przeor/photocleaner/timeline/`, tests:
`app/src/test/java/pl/przeor/photocleaner/timeline/`. The build and the library versions are
described in the [README](../README.md).

Button names and labels are given here as they appear on screen. The function:

1. lets you pick a folder of the phone's own storage,
2. scans it recursively for photos and videos,
3. reads the capture date from the metadata (EXIF `DateTimeOriginal` for photos, the `mvhd` atom for MP4/MOV/3GP, `MediaMetadataRetriever` as a last resort),
4. lays the files out on a timeline grouped by month and day,
5. lets you hold a thumbnail and drag it to another day or between other files,
6. asks for confirmation before it writes, showing the old and the new date,
7. marks files without a date in the metadata with a red frame (on the timeline they then stand by the date from the file name or by the modification time),
8. marks files that do not come from a Samsung Galaxy with a blue frame. It reads the maker of a photo from EXIF `Make`/`Model`, and of a video from the keys `com.android.manufacturer`/`com.android.model`, the iTunes tags `©mak`/`©mod` (old iPhones), the Samsung Camera atom `smta` (the model in `mdln`) and the `auth` field ("Galaxy S23 Ultra"). SEF data alone (`sefd`/the `SEFT` trailer) is not enough – the editor of Samsung Gallery adds it to other makers' videos too. No maker = blue frame; the details window explains where the result comes from,
9. marks files that are not named the way the camera of a Samsung Galaxy names them (`20260131_142530.jpg`) with a green frame, and gives them such a name on request,
10. on a tap on a thumbnail shows the details: a larger preview, the capture date, the time zone and its source, the camera, the name and size of the file, and an "Open" button.

## How dragging works

- A drop **on a day header** – the file gets that day and keeps its time of day.
- A drop **on a month header** – the same day of the month (clamped to the length of the month) and the same time of day.
- A drop **on the left/right half of another thumbnail** – 1 second before / after that file.
- A drop on the empty space at the end of a row – right after the last file in that row.
- A drop that gives the same second in the same zone offset changes nothing, and the app says so. The same second in another offset is a change: the timeline is sorted by local time, so a file dropped next to a file from another zone that happens to be a second away moves next to it (earlier the app answered that the date was the same and did nothing).
- At the edge of the screen the list scrolls by itself.
- A file with a red frame that is held and released in place (with no drop target) gets a proposal of the date from its file name (`IMG_20240501_120000.jpg` → 1 May 2024, 12:00:00), read as local time in the zone of the nearest file on the timeline that has a zone of its own. The neighbour is looked for in the whole folder, also when the "Show only files without a date" filter is on – among files without a date alone there is nobody to borrow a zone from. When the name holds no date, a message appears.
- In the confirmation dialog two sliders let you adjust the hour and the minutes of the new date (the seconds stay).
- The fast-scroll handle appears at the right edge while the list is scrolled; it can be grabbed and dragged, and a bubble shows the day under the thumb.

## File names

The details of a file with a green frame offer "Rename to …" with the name its capture date makes, in the zone the timeline shows the file in. There is nothing to type, and a file without a capture date in its metadata cannot be renamed. The extension stays (`.jpeg` becomes `.jpg`), and a video or a HEIC photo named that way has no green frame. Such a name may end in `_lr`, the user's mark for a photo edited in Lightroom (`20260131_142530_lr.jpg`). A file with another name that ends in `_lr` has a green frame like any other, and a rename keeps its `_lr`.

- A name that another file of the folder has is refused; no file is overwritten and no number is added.
- The button is disabled while the folder is being read. The date is read from the file once more before the rename, which is refused when the list shows another one.
- After a rename the last date change of that file can no longer be undone.
- Duplicates leaves the file out of its results until its next scan. A Geo review that is open still has the file under its old name and reports an error when it is to use it; a new scan finds it again.
- Only files with a green frame are renamed. A name that is given up then never has the camera's form, so the app never gives it to another file, and what an open Geo review holds under an old name does not go to the wrong photo.

## Time zone

Every file is shown and sorted by its own local time: from EXIF `OffsetTimeOriginal` (0x9011; as a fallback `OffsetTimeDigitized` 0x9012 and `OffsetTime` 0x9010, format `+02:00`) for photos, and for videos from the offset in the textual QuickTime date (`com.apple.quicktime.creationdate` or `©day`, e.g. `+0200`) or from Samsung's key `samsung.android.utc_offset` (e.g. `+0100`), which Galaxy videos have beside the UTC time in `mvhd`.

When a file has no zone of its own (`model/ZoneResolver`):

- a photo without `OffsetTime*` stays in the device's zone – its EXIF time is local time, so that is how it is shown without a shift;
- a video without a textual date and without the `samsung.android.utc_offset` key has only the UTC time in `mvhd`, so it borrows the zone of the photo nearest in time (or of a video with a zone) taken within 7 days; with no such neighbour it uses the device's zone;
- files without a date in the metadata are in the device's zone.

This way a video from Dubai dropped next to a photo with `+04:00` is shown next to it after the write, not 3 hours earlier in the phone's zone.

When a date is changed, the zone is chosen like this:

| Drop | Zone of the new date |
| --- | --- |
| next to another file (copying its date) | the zone the neighbour is shown in |
| on a day / month header | the zone the dragged file is shown in |
| a video without a zone of its own (any drop) | the zone the video will borrow from the photos around the new place – worked out in advance, so that after the write it stands where it was dropped |
| the date from the file name (holding a file without a date) | the zone of the photo nearest in time (or of a video with a zone) within 7 days of the place where the file stands on the timeline – the same rule as for a video without a zone of its own; with no such neighbour the device's zone |
| in the other cases | the device's zone |

The dialog shows which zone will be written and where it comes from. In a JPEG it goes into `OffsetTimeOriginal`, `OffsetTimeDigitized` and `OffsetTime`; in MP4/MOV into the textual QuickTime date and into the `samsung.android.utc_offset` key, if the file has it (overwritten in the same format, `+0100` or `+01:00`; `mvhd` itself is always in UTC).

A video without a zone of its own borrows it at the moment that will be written – and that moment depends on the zone. The zone chosen for the first approximation (the same time of day on the new day) may no longer be the nearest one once the time is worked out again, and the video would then show at a different time, or on a different day, than the preview announced. That is why the app looks for a pair "moment and zone" that agrees with itself (`settleBorrowedZone` in `ui/DropLogic`), and does so afresh after every move of the hour and minute sliders in the dialog. When there is no such pair – the chosen time falls between photos of two zones, each of which "hands" the video to the other – the dialog shows the time and the zone the video will really be shown in, and explains why it differs from the one that was set.

The textual date of a video is rewritten in the form and length it has in the file: with the offset `+0200` or `+02:00`, with a fraction of a second or without. A date written in UTC (`…Z`) has no room for another offset, so it stays in UTC, and a date in a form the app does not know stays untouched. In both cases the moment is written correctly (in `mvhd`), but the file still gives the old zone – the message after the write then says that the zone was not written. Text that is not a date is never overwritten. Every form the write keeps the app can also read (`meta/Parsers`): the fraction of a second may have 1 to 9 digits with both notations of the zone.

## Writing the date

| Format | How it is written |
| --- | --- |
| JPEG | overwriting the existing EXIF fields in place (`DateTimeOriginal`, `DateTimeDigitized`, `DateTime`, `OffsetTime*`; `SubSecTime*` are zeroed) – a few dozen bytes change, the rest of the file stays untouched. When fields are missing (a photo without a date, or without the zone field that has to be written), the file is rewritten through ExifInterface – see below. The phone's zone need not be written – a date without a zone field is read in it – so such a photo is overwritten in place, and the message says that the zone was not written |
| HEIC, HEIF, AVIF | only overwriting the existing fields in place (the EXIF block is found through `meta/iinf/iloc`). Fields cannot be added, so a photo without a date in the metadata cannot be written; when the zone field is missing, the local time alone is written and the message says so |
| PNG, WebP | rewriting the file through ExifInterface |
| MP4, MOV, M4V, 3GP | patching `creation_time`/`modification_time` in place in `mvhd`, `tkhd`, `mdhd`; the textual QuickTime dates (in the form they have in the file) and the `samsung.android.utc_offset` key are overwritten too |
| DNG, GIF, MKV, WebM, AVI… | read-only – the dialog says so and blocks the write |

### Write safety and undo

Every write and every undo goes through `files/SafeWriter`, described in the [README](../README.md#one-app-four-functions): the date goes into a copy of the file, which then takes the file's place in one step. "In place" in the table above is about that copy: nothing in it moves. The app reads the date back from the copy first, and after a rewrite through ExifInterface also checks that the image still decodes to the same dimensions. Whatever fails before the last step, the file is as it was.

The last date change can be taken back with the "Undo" button in the message after the write or with the "Undo date change" item in the menu. The file comes back byte for byte, so fractional seconds, zone fields and everything else the write changed come back too, and so does its modification time.

- When somebody else has written to the file since, the undo is refused and no longer offered. After a failure of the storage it can be tried again.
- Only the last change is remembered. It is lost after the next change, when another folder is picked and when Timeline is left or the app is closed. A change that fails does not take it away.
- When the file cannot be read again right after a successful write or undo, the app reports no error and does not show the file as "without a date": it shows it with the date that was written (or as it was before the change), and the undo remains available. The zone is then shown only when the file gives it itself after the write. A video that gives no zone still gives none after the write (it has no field for it), so it goes on borrowing a zone from the files around it.
- While a date write or an undo is in progress, the screen cannot be left and the folder cannot be changed.

A date before 1980 cannot be written: metadata readers reject earlier years as implausible, so after such a write the file would be shown as "without a date" although the write worked. The app refuses before the write; the year counts both in the chosen zone and in UTC.

## File modification time (Samsung Gallery)

Samsung Gallery dates videos by the file's modification time, not by the MP4 metadata, so a video with a changed date would show there under the date of the edit. That is why a write also sets the file's modification time to the new capture date, and the file is indexed again by the media scanner (`files/FileTimes`). The confirmation dialog says so.

A failure to set the file's time never turns a successful write into an error. When it fails, the message says that the date was written and the file's time was not, and the undo remains available.

## Scanning

Every scan – on start, after a folder is picked and with the refresh button – reads the metadata of every file afresh. Nothing is remembered between scans except the folder. The timeline fills in when the scan ends. During a refresh the list on screen stays until then; picking another folder clears it at once.

- A subfolder that could not be listed is left out. A note above the timeline then says how many such subfolders there were, and stays as long as this list is on screen. If the picked folder itself cannot be listed, the scan ends with an error; after a refresh the list on screen stays as it was.
- A confirmation window for a date change opened on a file from the list on screen is closed with a message when the scan then did not find that file or read something else from it than the window shows: another date, another zone, or it could not read it this time (`UiState.staleIn`). Otherwise the confirmation would overwrite a date nobody saw. The same is checked once more at the moment of confirmation: the date is written only into a file that is on the current list and looks as the window shows. Size and modification time alone do not close the window. A write that is already running ends normally.
- A file that could not be opened during the scan, or whose read broke off after it was opened, is shown like a file without a date. In a video a storage error is told apart from a header the parser does not understand (`meta/ReadWatch`): only the former means "not read". A video that neither the header parser nor the system's reader managed to open counts as unread too: "without a date" is only a video at least one of them read.
- Right before every date write the app reads the file once more (`DateWriter.refusal`) and writes only when the file can be read and holds what the list shows: the same date in the same zone, or no date. Another program may have changed the file after it was read. If the file has a different date or zone than is shown, has a date the list does not show yet, or no longer has the one shown, nothing is written – otherwise the real date would be replaced before anyone saw it – and the file at once shows on the timeline with what it really holds. If the file cannot be read at the moment, the write is refused too.
- The same goes for a file not read during the scan, which looks like a file without a date but may have one: the write goes on only when the file can be read now and really has no date. It also goes for a file the app itself wrote a date to a moment ago and could not read again: the list then shows what was written, and the file is compared with that.

## Structure

The paths below are relative to the package `pl.przeor.photocleaner.timeline`.

- `scan/FolderScanner` – lists the folder with all its subfolders (`files/PhoneFolder`, shared by all functions) and reads the metadata of several files at once (`files/inParallel`). It returns the list of files together with the number of subfolders it could not list (`FolderScanner.Result`), and the screen shows that number from `UiState.unreadableFolders`. A cancelled scan (another folder was picked) no longer reports progress.
- `meta/MetadataReader`, `meta/Mp4DateWriter`, `meta/ExifInPlaceWriter` (with `ExifLocator` and `ExifDateFields`), `meta/ExifDateWriter`, `meta/DateWriter` – reading and writing dates.
- `ui/TimelineGrid` – the grid with headers, the "hold and drag" gesture, the preview of the target and of the new date.
- `ui/DropLogic` – the pure logic that works out the drop target, the new date, the zone for a date from the file name and the zone a video borrows (unit-tested).
- `ui/ConfirmDateChangeDialog` – the confirmation with the old and the new date.
