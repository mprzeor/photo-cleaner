package pl.przeor.photocleaner.timeline.io

/**
 * Whether a document that cannot be opened is known to be gone for good, judged from what its
 * provider says. Whatever the app still holds for a document – an unfinished save, the bytes to
 * take a write back – is let go of only on a clear answer; anything short of one means "not known",
 * and then it is kept.
 */
internal object Presence {
    /** What a provider said when it was asked for one document. */
    enum class Answer {
        /** It has the document. */
        ROW,

        /** It answered, and has no such document. */
        NO_ROW,

        /** It gave no answer at all. */
        NOTHING,

        /** It is still loading, reported an error, or refused. */
        UNCLEAR,
    }

    /**
     * The providers of the phone's own storage. They look at the file system when they are asked,
     * so what they say about a file is how things are. The framework turns their "no such file"
     * into no answer at all, which is why [Answer.NOTHING] counts for them.
     */
    private val LOCAL = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
    )

    fun isLocal(authority: String?): Boolean = ExactRead.providerOf(authority) in LOCAL

    /**
     * True only when the document is known to be gone. [document] is the provider's answer for
     * the document itself, [folder] for the picked folder it was reached through (null when there
     * is none).
     *
     * The folder has to answer in either case: that is the one sign that the provider was able to
     * look. A provider that fails for a moment gives no answer for the document and none for the
     * folder, exactly like a card that is out – and that the volume is mounted does not tell the
     * two apart. So a document whose whole picked folder was removed is not known to be gone
     * either, and what the app holds for it waits.
     *
     * A provider elsewhere – cloud storage – has to say in so many words that it has no such
     * document, while showing the folder: no answer, or one that is still loading or failed, may
     * come from being offline, with the folder served from what it remembers.
     */
    fun isGone(local: Boolean, document: Answer, folder: Answer?): Boolean = when {
        document == Answer.ROW || document == Answer.UNCLEAR -> false
        folder != Answer.ROW -> false
        local -> true
        else -> document == Answer.NO_ROW
    }
}
