package pl.przeor.photocleaner.geo

/**
 * What a review counts per file rather than per time the file comes up. After an undo the review
 * goes back to the file that was written to and walks forward again, over the same files; each of
 * them is still one file. [K] is whatever tells two files apart – the address of the document.
 */
class ReviewCounts<K> {
    private val unsupportedFiles = HashSet<K>()
    private val unmatchedFiles = HashSet<K>()

    /** Files passed over because their format cannot be written. */
    val unsupported: Int get() = unsupportedFiles.size

    /** Files shown without any proposal. */
    val unmatched: Int get() = unmatchedFiles.size

    fun passedOver(file: K) {
        unsupportedFiles += file
    }

    /** [file] is shown, with proposals or without. What was said of it the last time it was shown no longer counts. */
    fun shown(file: K, withProposals: Boolean) {
        if (withProposals) unmatchedFiles -= file else unmatchedFiles += file
    }

    fun clear() {
        unsupportedFiles.clear()
        unmatchedFiles.clear()
    }
}
