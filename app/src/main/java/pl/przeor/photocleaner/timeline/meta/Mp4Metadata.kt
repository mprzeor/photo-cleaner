package pl.przeor.photocleaner.timeline.meta

import pl.przeor.photocleaner.timeline.meta.Mp4Atoms.Atom
import pl.przeor.photocleaner.timeline.model.CameraInfo
import pl.przeor.photocleaner.timeline.model.SamsungMarker

/**
 * Who recorded an MP4/MOV. Maker and model come from Android's `com.android.manufacturer` / `.model`
 * keys, Apple's `com.apple.quicktime.make` / `.model`, the iTunes `©mak` / `©mod` tags of old iPhones
 * and cameras, Samsung Camera's `smta/mdln` model and `auth` ("Galaxy S23 Ultra"), or the `@sec` block
 * of old Samsung cameras. Samsung-only structures are reported as [SamsungMarker]s.
 */
object Mp4Metadata {
    private const val SAMSUNG_TRAILER = "SEFT"
    private const val C = "\u00A9"
    private val PLAIN_UDTA_TEXT = setOf("${C}mak", "${C}mod", "${C}swr", "${C}too", "auth")

    fun read(target: RandomAccessTarget): CameraInfo? {
        val loaded = Mp4Atoms.load(target) ?: return null
        return from(loaded.moov, loaded.topLevelTypes, readTrailer(target))
    }

    /** The last 4 bytes of the file (Samsung's SEF data ends with `SEFT`), or null for tiny files. */
    fun readTrailer(target: RandomAccessTarget): ByteArray? {
        val size = target.size()
        return if (size >= 4) Mp4Atoms.readBytes(target, size - 4, 4) else null
    }

    fun from(moov: ByteArray, topLevelTypes: Set<String>, trailer: ByteArray?): CameraInfo {
        val moovAtom = Mp4Atoms.moovAtom(moov)
        val keyed = Mp4Atoms.keyedStrings(moov, moovAtom)
        val itunes = Mp4Atoms.itunesStrings(moov, moovAtom)
        val udta = readUdta(moov, moovAtom)

        val markers = LinkedHashSet(udta.markers)
        if ("sefd" in topLevelTypes) markers += SamsungMarker.SEFD
        val trailerMarked = trailer != null && trailer.size >= 4 &&
            String(trailer, trailer.size - 4, 4, Mp4Atoms.LATIN1) == SAMSUNG_TRAILER
        if (trailerMarked && SamsungMarker.SEFD !in markers) markers += SamsungMarker.SEF_TRAILER

        val author = first(keyed["com.apple.quicktime.author"], itunes["${C}aut"], udta.text["auth"])
        return CameraInfo(
            make = first(
                keyed["com.android.manufacturer"], keyed["com.apple.quicktime.make"],
                itunes["${C}mak"], udta.text["${C}mak"], udta.secMake,
            ),
            model = first(
                keyed["com.android.model"], keyed["com.apple.quicktime.model"],
                itunes["${C}mod"], udta.text["${C}mod"], udta.smtaModel, udta.secModel,
            ),
            // Samsung puts the marketing name into the author field; anyone else's author is a person.
            marketingName = author?.takeIf { CameraInfo.looksLikeGalaxy(it) },
            software = first(
                keyed["com.apple.quicktime.software"], itunes["${C}swr"], itunes["${C}too"],
                udta.text["${C}swr"], udta.text["${C}too"],
            ),
            androidVersion = first(keyed["com.android.version"]),
            samsungMarkers = markers,
        )
    }

    private class UdtaInfo(
        val text: Map<String, String>,
        val smtaModel: String?,
        val secMake: String?,
        val secModel: String?,
        val markers: Set<SamsungMarker>,
    )

    private fun readUdta(buf: ByteArray, moovAtom: Atom): UdtaInfo {
        val text = LinkedHashMap<String, String>()
        var smtaModel: String? = null
        var secMake: String? = null
        var secModel: String? = null
        val markers = LinkedHashSet<SamsungMarker>()
        for (udta in Mp4Atoms.children(buf, moovAtom)) {
            if (udta.type != "udta") continue
            for (child in Mp4Atoms.childrenOrEmpty(buf, udta)) {
                when (child.type) {
                    in PLAIN_UDTA_TEXT -> Mp4Atoms.udtaText(buf, child)?.let { text.putIfAbsent(child.type, it) }
                    "smta" -> {
                        markers += SamsungMarker.SMTA
                        if (smtaModel == null) smtaModel = smtaModel(buf, child)
                    }
                    "@sec" -> {
                        markers += SamsungMarker.SEC
                        val body = child.bodyOffset.toInt()
                        if (secMake == null) secMake = Mp4Atoms.nulString(buf, body, 32)
                        if (secModel == null) secModel = Mp4Atoms.nulString(buf, body + 32, 32)
                    }
                    "sefd" -> markers += SamsungMarker.SEFD
                }
            }
        }
        return UdtaInfo(text, smtaModel, secMake, secModel, markers)
    }

    /** The `mdln` child of Samsung's `smta` atom (whose body starts with 4 bytes of version/flags). */
    private fun smtaModel(buf: ByteArray, smta: Atom): String? {
        val start = smta.bodyOffset.toInt()
        val end = smta.end.toInt()
        for (offset in intArrayOf(4, 0)) {
            val kids = runCatching { Mp4Atoms.parseChildren(buf, start + offset, end) }.getOrNull() ?: continue
            if (kids.isEmpty() || !kids.all { k -> k.type.all { c -> c in ' '..'~' } }) continue
            val mdln = kids.firstOrNull { it.type == "mdln" } ?: return null
            return Mp4Atoms.nulString(buf, mdln.bodyOffset.toInt(), mdln.bodySize.toInt())
        }
        return null
    }

    private fun first(vararg values: String?): String? =
        values.firstNotNullOfOrNull { it?.trim()?.trimEnd('\u0000')?.takeIf { s -> s.isNotEmpty() } }
}
