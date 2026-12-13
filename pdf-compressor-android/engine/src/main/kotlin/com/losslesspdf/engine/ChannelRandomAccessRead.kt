package com.losslesspdf.engine

import org.apache.pdfbox.io.RandomAccessRead
import org.apache.pdfbox.io.RandomAccessReadView
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentHashMap

/**
 * PDFBox input backed by a [FileChannel] using positional reads, so a PDF never has to be
 * loaded into memory. On Android the channel comes from the file descriptor of a content://
 * URI, which avoids copying a 500 MB input before work can start.
 *
 * Positional reads (pread) do not share a file pointer, so [createView] hands each thread its
 * own lightweight reader over the same channel, like PDFBox's RandomAccessReadBufferedFile.
 */
class ChannelRandomAccessRead private constructor(
    private val channel: FileChannel,
    private val length: Long,
    private val owner: Closeable?,
    private val isRoot: Boolean,
) : RandomAccessRead {

    /** @param owner closed together with this reader (e.g. the ParcelFileDescriptor). */
    constructor(channel: FileChannel, owner: Closeable? = null) : this(channel, channel.size(), owner, true)

    private val cache = object : LinkedHashMap<Long, ByteArray>(MAX_PAGES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>): Boolean =
            size > MAX_PAGES
    }
    private val children = ConcurrentHashMap<Long, ChannelRandomAccessRead>()

    private var position = 0L
    private var pageStart = -1L
    private var page: ByteArray = EMPTY
    private var pageLength = 0

    @Volatile
    private var closed = false

    override fun read(): Int {
        checkClosed()
        if (position >= length) return -1
        ensurePage()
        val b = page[(position - pageStart).toInt()].toInt() and 0xFF
        position++
        return b
    }

    override fun read(b: ByteArray, offset: Int, len: Int): Int {
        checkClosed()
        if (len == 0) return 0
        if (position >= length) return -1
        ensurePage()
        val inPage = (position - pageStart).toInt()
        val n = minOf(len, pageLength - inPage)
        System.arraycopy(page, inPage, b, offset, n)
        position += n
        return n
    }

    override fun getPosition(): Long {
        checkClosed()
        return position
    }

    override fun seek(position: Long) {
        checkClosed()
        if (position < 0) throw IOException("Invalid position $position")
        this.position = minOf(position, length)
    }

    override fun length(): Long = length

    override fun isClosed(): Boolean = closed

    override fun isEOF(): Boolean {
        checkClosed()
        return position >= length
    }

    override fun createView(startPosition: Long, streamLength: Long): RandomAccessReadView {
        checkClosed()
        val threadId = Thread.currentThread().id
        var child = children[threadId]
        if (child == null || child.isClosed) {
            child = ChannelRandomAccessRead(channel, length, null, false)
            children[threadId] = child
        }
        return RandomAccessReadView(child, startPosition, streamLength)
    }

    override fun close() {
        if (closed) return
        closed = true
        children.values.forEach { it.close() }
        children.clear()
        cache.clear()
        if (isRoot) {
            try {
                channel.close()
            } finally {
                owner?.close()
            }
        }
    }

    private fun ensurePage() {
        val start = position - (position % PAGE_SIZE)
        if (start == pageStart) return
        val cached = cache[start]
        val data = cached ?: readPage(start)
        if (cached == null) cache[start] = data
        page = data
        pageStart = start
        pageLength = minOf(PAGE_SIZE.toLong(), length - start).toInt()
    }

    private fun readPage(start: Long): ByteArray {
        val wanted = minOf(PAGE_SIZE.toLong(), length - start).toInt()
        val array = ByteArray(PAGE_SIZE)
        val buffer = ByteBuffer.wrap(array, 0, wanted)
        var at = start
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw IOException("Unexpected end of file at $at (file length $length)")
            at += n
        }
        return array
    }

    private fun checkClosed() {
        if (closed) throw IOException("ChannelRandomAccessRead already closed")
    }

    companion object {
        private const val PAGE_SIZE = 64 * 1024
        private const val MAX_PAGES = 32
        private val EMPTY = ByteArray(0)

        fun open(file: File): ChannelRandomAccessRead {
            val raf = RandomAccessFile(file, "r")
            return ChannelRandomAccessRead(raf.channel, raf)
        }
    }
}
