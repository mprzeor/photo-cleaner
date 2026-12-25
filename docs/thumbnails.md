# Thumbnails

Makes smaller copies of the photos in one folder. Code:
`app/src/main/java/pl/przeor/photocleaner/thumbnails/`, tests:
`app/src/test/java/pl/przeor/photocleaner/thumbnails/`.

- **Where they go:** `Photos/<year>/<folder>` in the phone's own storage, next to `DCIM`. The year
  is the one the folder's name begins with: `2026.12 Dubai` gives `Photos/2026/2026.12 Dubai`. A
  folder whose name does not begin with a year is refused. Missing folders are created once there
  is a photo to copy.
- **Which files:** the photos directly in the picked folder. Subfolders, videos, raw files
  (DNG and the like) and photos in the system Trash are left out.
- **Names:** `_thumb` is added and the copy is always a JPEG: `a.jpg` gives `a_thumb.jpg`,
  `a_lr.jpg` gives `a_lr_thumb.jpg`, `a.heic` gives `a_thumb.jpg`. When a folder has both `a.jpg` and
  `a.heic`, only one gets a thumbnail and the other is listed as left without one.
- **Size:** the longer side is at most 2048 pixels. A JPEG that is no larger is copied as it is.
- **A file that is already there is left alone** and its photo is skipped, so a run that was
  stopped goes on from where it was when the folder is picked again.
- **The originals are never opened for writing.** Each is read once, into the app's cache, and the
  thumbnail is made from that copy. It gets its real name only when it is complete.

## Metadata

For a JPEG the EXIF (with the location, the dates and the maker's own data), XMP, IPTC and comments
are carried over byte for byte, and the file keeps its modification time. The pixel size noted in
the EXIF is therefore still that of the original.

HEIC, PNG and WebP store their metadata in other ways. The usual EXIF fields, the location and XMP
(not from WebP) are carried over, the maker's own data is not, and an EXIF comment that is not plain
ASCII is lost. The picture is turned upright.

Two things do not fit into a smaller copy and are left out together with their marks in XMP: the
HDR gain map and the video of a motion photo. Only a JPEG that is copied as it is, because it is no
larger than 2048 pixels, keeps both: the file is whole, so the marks fit what is in it.

## Permissions

Access to all files, to create folders under `Photos` and to keep the modification time, and access
to photos with their location: without it Android takes the location out of what the app reads. The
app asks for both and does not start without them.
