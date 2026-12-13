package com.losslesspdf.engine

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** Thrown when a stream's data is not understood exactly; the stream is then left untouched. */
internal class UnsupportedDataException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Decoders for the general-purpose PDF filters. They are deliberately strict: anything a
 * lenient reader would have to guess about (truncated or corrupt data) raises an exception,
 * and the caller then keeps the original bytes. Predictors are *not* undone here; predicted
 * data is re-encoded as is, together with the same /DecodeParms.
 */
internal object Codecs {
    const val FLATE = "FlateDecode"
    const val LZW = "LZWDecode"
    const val ASCII_HEX = "ASCIIHexDecode"
    const val ASCII_85 = "ASCII85Decode"
    const val RUN_LENGTH = "RunLengthDecode"
    const val DCT = "DCTDecode"

    private val ABBREVIATIONS = mapOf(
        "Fl" to FLATE, "LZW" to LZW, "AHx" to ASCII_HEX, "A85" to ASCII_85,
        "RL" to RUN_LENGTH, "DCT" to DCT, "CCF" to "CCITTFaxDecode",
    )

    val GENERIC = setOf(FLATE, LZW, ASCII_HEX, ASCII_85, RUN_LENGTH)

    fun normalize(name: String): String = ABBREVIATIONS[name] ?: name

    fun decoder(name: String, input: InputStream, earlyChange: Int): InputStream = when (name) {
        FLATE -> StrictInflaterInputStream(input)
        LZW -> LzwInputStream(input, earlyChange)
        ASCII_HEX -> AsciiHexInputStream(input)
        ASCII_85 -> Ascii85InputStream(input)
        RUN_LENGTH -> RunLengthInputStream(input)
        else -> throw UnsupportedDataException("No decoder for $name")
    }
}

/** Base for decoders that produce output in chunks. */
internal abstract class ChunkedInputStream(protected val input: InputStream) : InputStream() {
    protected var buffer = ByteArray(8192)
    protected var bufferPos = 0
    protected var bufferLen = 0
    private var ended = false

    /** Refills [buffer]; returns false at the end of the data. */
    protected abstract fun refill(): Boolean

    override fun read(): Int {
        if (!ensure()) return -1
        return buffer[bufferPos++].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!ensure()) return -1
        val n = minOf(len, bufferLen - bufferPos)
        System.arraycopy(buffer, bufferPos, b, off, n)
        bufferPos += n
        return n
    }

    private fun ensure(): Boolean {
        while (bufferPos >= bufferLen) {
            if (ended) return false
            bufferPos = 0
            bufferLen = 0
            if (!refill()) {
                ended = true
                return bufferLen > 0
            }
        }
        return true
    }

    override fun close() = input.close()
}

internal class StrictInflaterInputStream(private val input: InputStream) : InputStream() {
    private val inflater = Inflater()
    private val inBuf = ByteArray(64 * 1024)
    private var done = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (done) return -1
        if (len == 0) return 0
        while (true) {
            val n = try {
                inflater.inflate(b, off, len)
            } catch (e: DataFormatException) {
                throw UnsupportedDataException("Corrupt Flate data", e)
            }
            if (n > 0) return n
            if (inflater.finished()) {
                done = true
                return -1
            }
            if (inflater.needsDictionary()) throw UnsupportedDataException("Flate preset dictionary")
            if (inflater.needsInput()) {
                val r = input.read(inBuf)
                if (r < 0) throw UnsupportedDataException("Truncated Flate data")
                inflater.setInput(inBuf, 0, r)
            }
        }
    }

    override fun close() {
        inflater.end()
        input.close()
    }
}

internal class LzwInputStream(input: InputStream, private val earlyChange: Int) : ChunkedInputStream(input) {
    private val prefix = IntArray(4096)
    private val suffix = ByteArray(4096)
    private val first = ByteArray(4096)
    private val length = IntArray(4096)
    private var nextCode = 258
    private var codeLength = 9
    private var previous = -1
    private var bitBuffer = 0
    private var bitCount = 0

    init {
        for (i in 0 until 256) {
            prefix[i] = -1
            suffix[i] = i.toByte()
            first[i] = i.toByte()
            length[i] = 1
        }
        buffer = ByteArray(4096)
    }

    private fun readCode(): Int {
        while (bitCount < codeLength) {
            val b = input.read()
            if (b < 0) return -1
            bitBuffer = (bitBuffer shl 8) or b
            bitCount += 8
        }
        bitCount -= codeLength
        return (bitBuffer ushr bitCount) and ((1 shl codeLength) - 1)
    }

    override fun refill(): Boolean {
        while (true) {
            val code = readCode()
            if (code < 0 || code == 257) return false
            if (code == 256) {
                nextCode = 258
                codeLength = 9
                previous = -1
                continue
            }
            if (previous == -1) {
                if (code > 255) throw UnsupportedDataException("Bad LZW code $code")
                emit(code)
            } else if (code < nextCode) {
                emit(code)
                if (nextCode < 4096) add(previous, first[code])
            } else if (code == nextCode && nextCode < 4096) {
                add(previous, first[previous])
                emit(code)
            } else {
                throw UnsupportedDataException("Bad LZW code $code")
            }
            previous = code
            val threshold = nextCode + earlyChange
            codeLength = when {
                threshold >= 2048 -> 12
                threshold >= 1024 -> 11
                threshold >= 512 -> 10
                else -> 9
            }
            return true
        }
    }

    private fun add(prev: Int, byte: Byte) {
        prefix[nextCode] = prev
        suffix[nextCode] = byte
        first[nextCode] = first[prev]
        length[nextCode] = length[prev] + 1
        nextCode++
    }

    private fun emit(code: Int) {
        val len = length[code]
        var c = code
        for (i in len - 1 downTo 0) {
            buffer[i] = suffix[c]
            c = prefix[c]
        }
        bufferLen = len
    }
}

internal class AsciiHexInputStream(input: InputStream) : ChunkedInputStream(input) {
    override fun refill(): Boolean {
        var n = 0
        var high = -1
        while (n < buffer.size) {
            val c = input.read()
            if (c < 0 || c == '>'.code) {
                if (high >= 0) buffer[n++] = (high shl 4).toByte()
                bufferLen = n
                return false
            }
            if (isWhite(c)) continue
            val v = Character.digit(c, 16)
            if (v < 0) throw UnsupportedDataException("Bad ASCIIHex character $c")
            if (high < 0) {
                high = v
            } else {
                buffer[n++] = ((high shl 4) or v).toByte()
                high = -1
            }
        }
        // Keep a dangling high nibble for the next call.
        if (high >= 0) throw IllegalStateException("unreachable")
        bufferLen = n
        return true
    }
}

internal class Ascii85InputStream(input: InputStream) : ChunkedInputStream(input) {
    private val group = IntArray(5)

    override fun refill(): Boolean {
        var n = 0
        while (n <= buffer.size - 4) {
            var count = 0
            while (count < 5) {
                val c = input.read()
                if (c < 0 || c == '~'.code) {
                    n = flushPartial(count, n)
                    bufferLen = n
                    return false
                }
                if (isWhite(c)) continue
                if (c == 'z'.code && count == 0) {
                    repeat(4) { buffer[n++] = 0 }
                    count = -1
                    break
                }
                if (c < '!'.code || c > 'u'.code) throw UnsupportedDataException("Bad ASCII85 character $c")
                group[count++] = c - '!'.code
            }
            if (count == 5) {
                var value = 0L
                for (d in group) value = value * 85 + d
                if (value > 0xFFFFFFFFL) throw UnsupportedDataException("ASCII85 overflow")
                buffer[n++] = (value ushr 24).toByte()
                buffer[n++] = (value ushr 16).toByte()
                buffer[n++] = (value ushr 8).toByte()
                buffer[n++] = value.toByte()
            }
        }
        bufferLen = n
        return true
    }

    private fun flushPartial(count: Int, start: Int): Int {
        if (count <= 1) {
            if (count == 1) throw UnsupportedDataException("Dangling ASCII85 character")
            return start
        }
        var n = start
        var value = 0L
        for (i in 0 until 5) value = value * 85 + (if (i < count) group[i] else 84)
        if (value > 0xFFFFFFFFL) throw UnsupportedDataException("ASCII85 overflow")
        for (i in 0 until count - 1) buffer[n++] = (value ushr (24 - 8 * i)).toByte()
        return n
    }
}

internal class RunLengthInputStream(input: InputStream) : ChunkedInputStream(input) {
    init {
        buffer = ByteArray(128)
    }

    override fun refill(): Boolean {
        val len = input.read()
        if (len < 0 || len == 128) return false
        if (len < 128) {
            val count = len + 1
            var read = 0
            while (read < count) {
                val r = input.read(buffer, read, count - read)
                if (r < 0) throw UnsupportedDataException("Truncated RunLength data")
                read += r
            }
            bufferLen = count
        } else {
            val b = input.read()
            if (b < 0) throw UnsupportedDataException("Truncated RunLength data")
            val count = 257 - len
            java.util.Arrays.fill(buffer, 0, count, b.toByte())
            bufferLen = count
        }
        return true
    }
}

private fun isWhite(c: Int) = c == 0x20 || c == 0x0A || c == 0x0D || c == 0x09 || c == 0x0C || c == 0x00

/**
 * Applies PNG row filters (the PDF /Predictor 10-15 family), picking for each row the filter
 * with the smallest sum of absolute signed values, the heuristic libpng uses.
 */
internal class PngPredictorOutputStream(
    private val out: OutputStream,
    private val rowBytes: Int,
    private val bytesPerPixel: Int,
) : OutputStream() {
    private var previous = ByteArray(rowBytes)
    private var current = ByteArray(rowBytes)
    private val filtered = Array(5) { ByteArray(rowBytes) }
    private var fill = 0

    var rows = 0L
        private set
    val hasPartialRow: Boolean get() = fill != 0

    override fun write(b: Int) {
        current[fill++] = b.toByte()
        if (fill == rowBytes) encodeRow()
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        var remaining = len
        while (remaining > 0) {
            val n = minOf(remaining, rowBytes - fill)
            System.arraycopy(b, o, current, fill, n)
            fill += n
            o += n
            remaining -= n
            if (fill == rowBytes) encodeRow()
        }
    }

    private fun encodeRow() {
        val x = current
        val up = previous
        val bpp = bytesPerPixel
        val f0 = filtered[0]
        val f1 = filtered[1]
        val f2 = filtered[2]
        val f3 = filtered[3]
        val f4 = filtered[4]
        var c0 = 0L
        var c1 = 0L
        var c2 = 0L
        var c3 = 0L
        var c4 = 0L
        for (i in 0 until rowBytes) {
            val xi = x[i].toInt() and 0xFF
            val a = if (i >= bpp) x[i - bpp].toInt() and 0xFF else 0
            val b = up[i].toInt() and 0xFF
            val c = if (i >= bpp) up[i - bpp].toInt() and 0xFF else 0
            val v0 = xi
            val v1 = (xi - a) and 0xFF
            val v2 = (xi - b) and 0xFF
            val v3 = (xi - ((a + b) ushr 1)) and 0xFF
            val p = a + b - c
            val pa = Math.abs(p - a)
            val pb = Math.abs(p - b)
            val pc = Math.abs(p - c)
            val pred = if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
            val v4 = (xi - pred) and 0xFF
            f0[i] = v0.toByte(); c0 += cost(v0)
            f1[i] = v1.toByte(); c1 += cost(v1)
            f2[i] = v2.toByte(); c2 += cost(v2)
            f3[i] = v3.toByte(); c3 += cost(v3)
            f4[i] = v4.toByte(); c4 += cost(v4)
        }
        var best = 0
        var bestCost = c0
        if (c1 < bestCost) { best = 1; bestCost = c1 }
        if (c2 < bestCost) { best = 2; bestCost = c2 }
        if (c3 < bestCost) { best = 3; bestCost = c3 }
        if (c4 < bestCost) { best = 4 }
        out.write(best)
        out.write(filtered[best], 0, rowBytes)
        val t = previous
        previous = current
        current = t
        fill = 0
        rows++
    }

    private fun cost(v: Int): Int = if (v < 128) v else 256 - v

    override fun flush() = out.flush()
    override fun close() = out.close()
}
