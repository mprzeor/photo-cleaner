package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.time.ZoneId

/**
 * Sets the capture date of a photo by overwriting its existing EXIF date fields where they are.
 * Fewer than a hundred bytes change and nothing moves, so an interrupted write cannot damage the
 * image. It could leave some date fields with the new date and others with the old one – the new
 * time of day with the old zone; a write that fails is therefore taken back, and one that is cut
 * short by the app being killed is settled on the next start (see [PatchApplier], [PatchJournal]).
 */
object ExifInPlaceWriter {
    enum class Container { JPEG, HEIF }

    enum class Status {
        /**
         * The date was written and reads back as exactly the requested instant: the zone went in
         * with it, or the file has no field for it and the device zone, which readers then
         * assume, has the same offset ([Result.zoneStored] tells which).
         */
        WRITTEN,
        /** The local time was written, but the file has no offset field, so the zone was not stored. */
        WRITTEN_WITHOUT_ZONE,
        /** Nothing was written: an exact result needs an offset field that the file does not have. */
        NOT_EXACT,
        /** Nothing was written: no EXIF block, no date field, or a field that cannot be overwritten in place. */
        CANNOT_PATCH,
    }

    /**
     * [patches] are the ranges the write changed. Empty when nothing was written, and also when the
     * file already held exactly the requested date: there is nothing to change then, nor to undo.
     * [zoneStored] is true when the file has the field that holds the zone of the date readers
     * use, so that the zone is in the file. A date can be [Status.WRITTEN] without: the file then
     * names no zone, as before, and reads back as another instant where the device zone differs.
     */
    class Result(val status: Status, val patches: List<BytePatch> = emptyList(), val zoneStored: Boolean = false) {
        val written: Boolean get() = status == Status.WRITTEN || status == Status.WRITTEN_WITHOUT_ZONE
    }

    private class Prepared(val block: TiffBlock, val tiff: ByteArray, val plan: ExifDateFields.Plan)

    /**
     * Writes [epochMillis] as local time in [zone]. With [requireExact] the file is left untouched
     * unless reading it back would give exactly that instant (see [ExifDateFields.Plan.exact]);
     * [deviceZone] is the zone readers assume for a date without an offset field. [apply] carries
     * the write out; pass [SafePatch.applier] when [target] is a document of the user's.
     */
    fun write(
        target: RandomAccessTarget,
        container: Container,
        epochMillis: Long,
        zone: ZoneId,
        deviceZone: ZoneId,
        requireExact: Boolean,
        apply: PatchApplier = PatchApplier.Direct,
    ): Result {
        val prepared = prepare(target, container, epochMillis, zone, deviceZone) ?: return Result(Status.CANNOT_PATCH)
        val plan = prepared.plan
        if (!plan.exact && requireExact) return Result(Status.NOT_EXACT)

        val base = prepared.block.offset
        // A field that already holds what is asked for is left out: writing it changes nothing, and
        // a range that is the same before and after cannot tell an undo whether the write is still there.
        val changes = plan.patches.map {
            BytePatch(base + it.position, prepared.tiff.copyOfRange(it.position, it.position + it.bytes.size), it.bytes)
        }.filterNot { it.changesNothing }
        apply.run(target, changes) {
            val written = Mp4Atoms.readBytes(target, base, prepared.block.length)
            for (patch in plan.patches) {
                val actual = written.copyOfRange(patch.position, patch.position + patch.bytes.size)
                if (!actual.contentEquals(patch.bytes)) throw IOException("The date fields differ from the requested date after writing")
            }
        }
        return Result(if (plan.exact) Status.WRITTEN else Status.WRITTEN_WITHOUT_ZONE, changes, plan.zoneStored)
    }

    /** Everything that happens before the first byte is written; null when the file cannot be patched in place. */
    private fun prepare(target: RandomAccessTarget, container: Container, epochMillis: Long, zone: ZoneId, deviceZone: ZoneId): Prepared? =
        try {
            val block = when (container) {
                Container.JPEG -> ExifLocator.inJpeg(target)
                Container.HEIF -> ExifLocator.inHeif(target)
            }
            if (block == null) {
                null
            } else {
                val tiff = Mp4Atoms.readBytes(target, block.offset, block.length)
                ExifDateFields.plan(tiff, ExifDateFields.locate(tiff), epochMillis, zone, deviceZone)?.let { Prepared(block, tiff, it) }
            }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
}
