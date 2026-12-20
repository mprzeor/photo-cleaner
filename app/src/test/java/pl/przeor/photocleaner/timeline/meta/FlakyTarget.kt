package pl.przeor.photocleaner.timeline.meta

import java.io.IOException
import java.nio.ByteBuffer

/** What a test throws where the process would have been killed: nothing catches it, so no clean-up runs. */
class Killed : Error("the process was killed")

/** A file in memory whose writes can be made to fail, or to end the process, at a chosen point. */
class FlakyTarget(var data: ByteArray) : RandomAccessTarget {
    /** Writes so far, counting the failed ones. */
    var writes = 0

    /** This write (the first is 1) fails; the ones after it work again. */
    var failAt = -1

    /** This write and every one after it fail: the storage went away. */
    var failFrom = Int.MAX_VALUE

    /** The process is killed in this write, after [tornAfter] of its bytes went in. */
    var killAt = -1
    var tornAfter = 0

    /** Runs before each write, e.g. to look at what is on disk by then. */
    var beforeWrite: () -> Unit = {}

    override fun size(): Long = data.size.toLong()

    override fun readFully(position: Long, dst: ByteBuffer) {
        if (position + dst.remaining() > data.size) throw IOException("EOF")
        dst.put(data, position.toInt(), dst.remaining())
    }

    override fun writeFully(position: Long, src: ByteBuffer) {
        beforeWrite()
        writes++
        if (writes == killAt) {
            repeat(tornAfter) { data[position.toInt() + it] = src.get() }
            throw Killed()
        }
        if (writes == failAt || writes >= failFrom) throw IOException("storage went away")
        src.get(data, position.toInt(), src.remaining())
    }

    override fun flush() {}

    override fun close() {}
}
