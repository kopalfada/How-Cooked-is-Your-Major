package com.losslesspdf.engine

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** A chunk of bytes held in memory, or in a temporary file once it outgrows the memory limit. */
internal sealed class Blob : Closeable {
    abstract val size: Long
    abstract fun openStream(): InputStream

    /** Random access view; large blobs are memory-mapped rather than loaded. */
    abstract fun asByteBuffer(): ByteBuffer

    override fun close() {}
}

internal class ArrayBlob(private val array: ByteArray, private val length: Int) : Blob() {
    override val size: Long get() = length.toLong()
    override fun openStream(): InputStream = ByteArrayInputStream(array, 0, length)
    override fun asByteBuffer(): ByteBuffer = ByteBuffer.wrap(array, 0, length).slice()
}

internal class FileBlob(private val file: File) : Blob() {
    override val size: Long = file.length()
    override fun openStream(): InputStream = BufferedInputStream(FileInputStream(file), 256 * 1024)

    override fun asByteBuffer(): ByteBuffer {
        if (size > Int.MAX_VALUE) throw java.io.IOException("Blob too large to map: $size")
        RandomAccessFile(file, "r").use { raf ->
            return raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, size)
        }
    }

    override fun close() {
        file.delete()
    }
}

/**
 * An [OutputStream] that collects bytes in memory and transparently spills to a temporary file
 * in [tempDir] once more than [memoryLimit] bytes have been written.
 */
internal class BlobSink(private val tempDir: File, private val memoryLimit: Int) : OutputStream() {
    private var memory: ExposedByteArrayOutputStream? = ExposedByteArrayOutputStream(minOf(memoryLimit, 64 * 1024))
    private var file: File? = null
    private var fileOut: OutputStream? = null
    private var finished = false

    var size: Long = 0
        private set

    override fun write(b: Int) {
        val mem = memory
        if (mem != null && mem.size() + 1 <= memoryLimit) mem.write(b) else spill().write(b)
        size++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        val mem = memory
        if (mem != null && mem.size() + len <= memoryLimit) mem.write(b, off, len) else spill().write(b, off, len)
        size += len
    }

    private fun spill(): OutputStream {
        fileOut?.let { return it }
        tempDir.mkdirs()
        val f = File.createTempFile("blob", ".bin", tempDir)
        file = f
        val out = BufferedOutputStream(FileOutputStream(f), 256 * 1024)
        memory?.let { it.writeTo(out) }
        memory = null
        fileOut = out
        return out
    }

    /** Finishes writing and hands ownership of the bytes to the returned blob. */
    fun toBlob(): Blob {
        check(!finished) { "BlobSink already finished" }
        finished = true
        fileOut?.close()
        val f = file
        return if (f != null) FileBlob(f) else memory!!.let { ArrayBlob(it.buffer(), it.size()) }
    }

    /** Throws away whatever was written. */
    fun discard() {
        if (finished) return
        finished = true
        try {
            fileOut?.close()
        } catch (_: Exception) {
        }
        file?.delete()
        memory = null
    }

    override fun close() {
        // Ownership is transferred explicitly via toBlob() or discard().
    }
}

internal class ExposedByteArrayOutputStream(initial: Int) : java.io.ByteArrayOutputStream(initial) {
    fun buffer(): ByteArray = buf
}

/** Counts bytes and polls for cancellation; used to report progress while PDFBox writes. */
internal class ProgressOutputStream(
    out: OutputStream,
    private val cancel: CancellationSignal?,
    private val onBytes: (Long) -> Unit,
) : java.io.FilterOutputStream(out) {
    var count = 0L
        private set
    private var lastReport = 0L

    override fun write(b: Int) {
        out.write(b)
        advance(1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        advance(len.toLong())
    }

    private fun advance(n: Long) {
        count += n
        if (count - lastReport >= 1 shl 20) {
            lastReport = count
            if (cancel?.isCancelled() == true) throw CompressionCancelledException()
            onBytes(count)
        }
    }
}
