package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId

/**
 * Sets the capture date of a photo by overwriting its existing EXIF date fields where they are.
 * Fewer than a hundred bytes change and nothing moves.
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
     * [zoneStored] is true when the file has the field that holds the zone of the date readers
     * use, so that the zone is in the file. A date can be [Status.WRITTEN] without: the file then
     * names no zone, as before, and reads back as another instant where the device zone differs.
     */
    class Result(val status: Status, val zoneStored: Boolean = false) {
        val written: Boolean get() = status == Status.WRITTEN || status == Status.WRITTEN_WITHOUT_ZONE
    }

    private class Prepared(val block: TiffBlock, val plan: ExifDateFields.Plan)

    /**
     * Writes [epochMillis] as local time in [zone]. With [requireExact] the file is left untouched
     * unless reading it back would give exactly that instant (see [ExifDateFields.Plan.exact]);
     * [deviceZone] is the zone readers assume for a date without an offset field.
     */
    fun write(
        target: RandomAccessTarget,
        container: Container,
        epochMillis: Long,
        zone: ZoneId,
        deviceZone: ZoneId,
        requireExact: Boolean,
    ): Result {
        val prepared = prepare(target, container, epochMillis, zone, deviceZone) ?: return Result(Status.CANNOT_PATCH)
        val plan = prepared.plan
        if (!plan.exact && requireExact) return Result(Status.NOT_EXACT)

        val base = prepared.block.offset
        for (patch in plan.patches) target.writeFully(base + patch.position, ByteBuffer.wrap(patch.bytes))
        val written = Mp4Atoms.readBytes(target, base, prepared.block.length)
        for (patch in plan.patches) {
            val actual = written.copyOfRange(patch.position, patch.position + patch.bytes.size)
            if (!actual.contentEquals(patch.bytes)) throw IOException("The date fields differ from the requested date after writing")
        }
        return Result(if (plan.exact) Status.WRITTEN else Status.WRITTEN_WITHOUT_ZONE, plan.zoneStored)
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
                ExifDateFields.plan(tiff, ExifDateFields.locate(tiff), epochMillis, zone, deviceZone)?.let { Prepared(block, it) }
            }
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
}
