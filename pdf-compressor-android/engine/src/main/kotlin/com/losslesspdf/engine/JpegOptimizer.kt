package com.losslesspdf.engine

import java.io.OutputStream
import java.nio.ByteBuffer

/**
 * Lossless JPEG optimizer, equivalent in spirit to `jpegtran -optimize -copy none`.
 *
 * For baseline and extended-sequential Huffman JPEGs it decodes the entropy-coded data down to
 * its Huffman symbols, builds optimal Huffman tables from their actual frequencies, and writes
 * the very same symbols and extra bits with the new codes. Restart markers, which only add
 * error resilience, are removed (DC differences are re-derived across the old interval
 * boundaries). Quantized DCT coefficients, and therefore every decoded pixel, are untouched.
 * Progressive and 12-bit JPEGs are copied verbatim apart from metadata removal.
 *
 * Segments that PDF renderers never read are dropped: EXIF/XMP (APP1), Photoshop (APP13),
 * embedded thumbnails, comments, etc. JFIF (APP0), Adobe (APP14, which controls the colour
 * transform) and ICC profiles (APP2) are always kept.
 *
 * Every optimized image is re-parsed and its content hash (kept segments plus every decoded
 * symbol) compared with the original's before it is accepted.
 */
internal object JpegOptimizer {

    class Outcome(val huffmanOptimized: Boolean, val segmentsRemoved: Int, val contentHash: Long)

    /** Writes an optimized copy of [jpeg] to [out]. Returns null if the image must be kept as is. */
    fun optimize(jpeg: ByteBuffer, out: OutputStream, cancel: CancellationSignal?): Outcome? {
        val writer = SegmentWriter(out)
        val outcome = try {
            run(jpeg, writer, cancel)
        } catch (e: UnsupportedDataException) {
            null
        } catch (e: IndexOutOfBoundsException) {
            null
        }
        if (outcome != null) writer.flush()
        return outcome
    }

    /** Content hash used for verification, or null if [jpeg] cannot be parsed. */
    fun contentHash(jpeg: ByteBuffer, cancel: CancellationSignal? = null): Long? = try {
        run(jpeg, null, cancel)?.contentHash
    } catch (e: UnsupportedDataException) {
        null
    } catch (e: IndexOutOfBoundsException) {
        null
    }

    // ---------------------------------------------------------------------------------------

    private class Component(val id: Int, val h: Int, val v: Int) {
        var blocksPerLine = 0
        var blocksPerColumn = 0
    }

    private class Frame(val marker: Int, val precision: Int, val height: Int, val width: Int, val components: List<Component>) {
        val hMax = components.maxOf { it.h }
        val vMax = components.maxOf { it.v }
        val mcusPerLine = ceilDiv(width, 8 * hMax)
        val mcusPerColumn = ceilDiv(height, 8 * vMax)

        init {
            for (c in components) {
                c.blocksPerLine = ceilDiv(ceilDiv(width * c.h, hMax), 8)
                c.blocksPerColumn = ceilDiv(ceilDiv(height * c.v, vMax), 8)
            }
        }
    }

    private class ScanComponent(val component: Component, val dcTable: Int, val acTable: Int)

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b

    private fun fail(message: String): Nothing = throw UnsupportedDataException(message)

    private fun u8(buf: ByteBuffer, i: Int) = buf.get(i).toInt() and 0xFF
    private fun u16(buf: ByteBuffer, i: Int) = (u8(buf, i) shl 8) or u8(buf, i + 1)

    /**
     * Parses [jpeg] and, when [writer] is given, writes the optimized copy. With a null writer
     * it only computes the content hash (verification mode).
     */
    private fun run(jpeg: ByteBuffer, writer: SegmentWriter?, cancel: CancellationSignal?): Outcome? {
        val limit = jpeg.limit()
        if (limit < 4 || u16(jpeg, 0) != 0xFFD8) fail("Not a JPEG")
        val sof = findFrameMarker(jpeg)
        val decodeScans = when (sof?.first) {
            0xC0, 0xC1 -> sof.second == 8
            0xC2 -> false
            else -> return null // lossless, hierarchical or arithmetic-coded: leave alone
        }
        val hash = Hash()
        val dc = arrayOfNulls<HuffDecoder>(4)
        val ac = arrayOfNulls<HuffDecoder>(4)
        var frame: Frame? = null
        var restartInterval = 0
        var removed = 0
        writer?.marker(0xD8)
        var pos = 2
        while (true) {
            if (cancel?.isCancelled() == true) throw CompressionCancelledException()
            // Markers may be preceded by any number of 0xFF fill bytes.
            if (pos >= limit || u8(jpeg, pos) != 0xFF) fail("Expected marker at $pos")
            while (pos < limit && u8(jpeg, pos) == 0xFF) pos++
            if (pos >= limit) fail("Truncated JPEG")
            val marker = u8(jpeg, pos++)
            if (marker == 0xD9) {
                writer?.marker(0xD9)
                hash.add(0xD9)
                break
            }
            if (marker == 0x01 || marker in 0xD0..0xD8) fail("Unexpected marker $marker")
            val length = u16(jpeg, pos)
            if (length < 2 || pos + length > limit) fail("Bad segment length")
            val start = pos + 2
            val end = pos + length
            pos = end
            when (marker) {
                0xC0, 0xC1, 0xC2 -> {
                    frame = parseFrame(jpeg, marker, start, end)
                    writer?.segment(marker, jpeg, start, end)
                    hash.addSegment(marker, jpeg, start, end)
                }
                0xC4 -> {
                    if (decodeScans) {
                        parseHuffmanTables(jpeg, start, end, dc, ac)
                    } else {
                        writer?.segment(marker, jpeg, start, end)
                        hash.addSegment(marker, jpeg, start, end)
                    }
                }
                0xDB -> {
                    writer?.segment(marker, jpeg, start, end)
                    hash.addSegment(marker, jpeg, start, end)
                }
                0xDD -> {
                    if (end - start < 2) fail("Bad DRI")
                    restartInterval = u16(jpeg, start)
                    if (!decodeScans) {
                        writer?.segment(marker, jpeg, start, end)
                        hash.addSegment(marker, jpeg, start, end)
                    }
                    // Re-encoded scans carry no restart markers (they only add error
                    // resilience), so the DRI segment is dropped and not part of the hash.
                }
                in 0xE0..0xEF, 0xFE -> {
                    if (keepApplicationSegment(marker, jpeg, start, end)) {
                        writer?.segment(marker, jpeg, start, end)
                        hash.addSegment(marker, jpeg, start, end)
                    } else {
                        removed++
                    }
                }
                0xDA -> {
                    val f = frame ?: fail("Scan before frame")
                    hash.addSegment(marker, jpeg, start, end)
                    if (decodeScans) {
                        val scan = parseScan(jpeg, start, end, f, dc, ac)
                        val decoders = Pair(dc.copyOf(), ac.copyOf())
                        if (writer == null) {
                            pos = walkScan(jpeg, pos, f, scan, decoders, restartInterval, HashSink(hash), cancel)
                        } else {
                            val stats = StatsSink()
                            walkScan(jpeg, pos, f, scan, decoders, restartInterval, TeeSink(HashSink(hash), DcRewriter(stats)), cancel)
                            val tables = stats.buildTables()
                            writer.huffmanTables(tables)
                            writer.segment(marker, jpeg, start, end)
                            val encoder = EncodeSink(writer, tables)
                            pos = walkScan(jpeg, pos, f, scan, decoders, restartInterval, DcRewriter(encoder), cancel)
                            encoder.finish()
                        }
                    } else {
                        writer?.segment(marker, jpeg, start, end)
                        val scanEnd = findScanEnd(jpeg, pos)
                        writer?.raw(jpeg, pos, scanEnd)
                        hash.addRange(jpeg, pos, scanEnd)
                        pos = scanEnd
                    }
                }
                else -> fail("Unsupported marker ${Integer.toHexString(marker)}")
            }
        }
        if (writer != null && !decodeScans && removed == 0) return null
        return Outcome(decodeScans, removed, hash.value)
    }

    /** Returns (SOF marker, sample precision) of the first frame header, or null if absent. */
    private fun findFrameMarker(jpeg: ByteBuffer): Pair<Int, Int>? {
        var pos = 2
        val limit = jpeg.limit()
        while (pos + 4 <= limit) {
            if (u8(jpeg, pos) != 0xFF) return null
            while (pos < limit && u8(jpeg, pos) == 0xFF) pos++
            if (pos >= limit) return null
            val marker = u8(jpeg, pos++)
            if (marker == 0xD9 || marker == 0xDA) return null
            if (marker == 0x01 || marker in 0xD0..0xD8) return null
            val length = u16(jpeg, pos)
            if (length < 2) return null
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (pos + 2 >= limit) return null
                return Pair(marker, u8(jpeg, pos + 2))
            }
            pos += length
        }
        return null
    }

    private fun keepApplicationSegment(marker: Int, buf: ByteBuffer, start: Int, end: Int): Boolean {
        fun startsWith(s: String): Boolean {
            if (end - start < s.length) return false
            for (i in s.indices) if (u8(buf, start + i) != s[i].code) return false
            return true
        }
        return when (marker) {
            0xE0 -> startsWith("JFIF\u0000")
            0xE2 -> startsWith("ICC_PROFILE\u0000")
            0xEE -> startsWith("Adobe")
            else -> false
        }
    }

    private fun parseFrame(buf: ByteBuffer, marker: Int, start: Int, end: Int): Frame {
        if (end - start < 6) fail("Bad SOF")
        val precision = u8(buf, start)
        val height = u16(buf, start + 1)
        val width = u16(buf, start + 3)
        val count = u8(buf, start + 5)
        if (count < 1 || count > 4 || end - start < 6 + 3 * count) fail("Bad SOF component count")
        if (width == 0 || height == 0) fail("Height defined by DNL is not supported")
        val components = (0 until count).map { i ->
            val o = start + 6 + 3 * i
            val sampling = u8(buf, o + 1)
            val h = sampling ushr 4
            val v = sampling and 15
            if (h !in 1..4 || v !in 1..4) fail("Bad sampling factors")
            Component(u8(buf, o), h, v)
        }
        return Frame(marker, precision, height, width, components)
    }

    private fun parseHuffmanTables(
        buf: ByteBuffer, start: Int, end: Int,
        dc: Array<HuffDecoder?>, ac: Array<HuffDecoder?>,
    ) {
        var p = start
        while (p < end) {
            val tcTh = u8(buf, p++)
            val tc = tcTh ushr 4
            val th = tcTh and 15
            if (tc > 1 || th > 3) fail("Bad DHT class/id")
            if (p + 16 > end) fail("Truncated DHT")
            val bits = IntArray(17)
            var total = 0
            for (l in 1..16) {
                bits[l] = u8(buf, p++)
                total += bits[l]
            }
            if (total > 256 || p + total > end) fail("Bad DHT size")
            val values = IntArray(total) { u8(buf, p + it) }
            p += total
            val table = HuffDecoder(bits, values)
            if (tc == 0) dc[th] = table else ac[th] = table
        }
    }

    private fun parseScan(
        buf: ByteBuffer, start: Int, end: Int, frame: Frame,
        dc: Array<HuffDecoder?>, ac: Array<HuffDecoder?>,
    ): List<ScanComponent> {
        val count = u8(buf, start)
        if (count < 1 || count > 4 || end - start != 1 + 2 * count + 3) fail("Bad SOS")
        val result = (0 until count).map { i ->
            val id = u8(buf, start + 1 + 2 * i)
            val tables = u8(buf, start + 2 + 2 * i)
            val component = frame.components.firstOrNull { it.id == id } ?: fail("Unknown component $id")
            val td = tables ushr 4
            val ta = tables and 15
            if (td > 3 || ta > 3 || dc[td] == null || ac[ta] == null) fail("Missing Huffman table")
            ScanComponent(component, td, ta)
        }
        val p = start + 1 + 2 * count
        val ss = u8(buf, p)
        val se = u8(buf, p + 1)
        val approximation = u8(buf, p + 2)
        if (ss != 0 || se != 63 || approximation != 0) fail("Not a sequential scan")
        return result
    }

    /** End of a scan's entropy-coded data: the first marker that is not RSTn. */
    private fun findScanEnd(buf: ByteBuffer, from: Int): Int {
        var p = from
        val limit = buf.limit()
        while (p + 1 < limit) {
            if (u8(buf, p) == 0xFF) {
                val next = u8(buf, p + 1)
                if (next != 0x00 && next !in 0xD0..0xD7) return p
                p += 2
            } else {
                p++
            }
        }
        fail("Scan runs past the end of the data")
    }

    /**
     * Walks every block of a sequential scan, reporting each Huffman symbol and its extra bits
     * to [sink]. Returns the position of the marker that follows the scan.
     */
    private fun walkScan(
        buf: ByteBuffer,
        start: Int,
        frame: Frame,
        scan: List<ScanComponent>,
        decoders: Pair<Array<HuffDecoder?>, Array<HuffDecoder?>>,
        restartInterval: Int,
        sink: SymbolSink,
        cancel: CancellationSignal?,
    ): Int {
        val reader = BitReader(buf, start)
        val mcuCount: Long
        val blockDc: IntArray
        val blockAc: IntArray
        val blockComponent: IntArray
        if (scan.size == 1) {
            val c = scan[0]
            mcuCount = c.component.blocksPerLine.toLong() * c.component.blocksPerColumn
            blockDc = intArrayOf(c.dcTable)
            blockAc = intArrayOf(c.acTable)
            blockComponent = intArrayOf(frame.components.indexOf(c.component))
        } else {
            mcuCount = frame.mcusPerLine.toLong() * frame.mcusPerColumn
            val dcList = ArrayList<Int>()
            val acList = ArrayList<Int>()
            val componentList = ArrayList<Int>()
            for (c in scan) repeat(c.component.h * c.component.v) {
                dcList.add(c.dcTable)
                acList.add(c.acTable)
                componentList.add(frame.components.indexOf(c.component))
            }
            blockDc = dcList.toIntArray()
            blockAc = acList.toIntArray()
            blockComponent = componentList.toIntArray()
        }
        val dcDecoders = decoders.first
        val acDecoders = decoders.second
        var restartNumber = 0
        var mcu = 0L
        while (mcu < mcuCount) {
            if (restartInterval > 0 && mcu > 0 && mcu % restartInterval == 0L) {
                reader.restart(restartNumber)
                sink.restart(restartNumber)
                restartNumber = (restartNumber + 1) and 7
            }
            if ((mcu and 4095L) == 0L && cancel?.isCancelled() == true) throw CompressionCancelledException()
            for (b in blockDc.indices) {
                val dcId = blockDc[b]
                val acId = blockAc[b]
                val dcTable = dcDecoders[dcId]!!
                val acTable = acDecoders[acId]!!
                // DC coefficient difference.
                val s = reader.decode(dcTable)
                if (s > 16) fail("Bad DC category")
                sink.dc(dcId, blockComponent[b], s, reader.bits(s))
                // AC coefficients, parsed exactly like libjpeg's decode_mcu.
                var k = 1
                while (k < 64) {
                    val rs = reader.decode(acTable)
                    val r = rs ushr 4
                    val size = rs and 15
                    if (size != 0) {
                        k += r
                        sink.ac(acId, rs, reader.bits(size))
                    } else {
                        sink.ac(acId, rs, 0)
                        if (r != 15) break
                        k += 15
                    }
                    k++
                }
            }
            mcu++
        }
        return reader.endOfScan()
    }

    // --- Huffman decoding ----------------------------------------------------------------------

    private class HuffDecoder(bits: IntArray, private val values: IntArray) {
        private val maxCode = IntArray(18)
        private val valueOffset = IntArray(18)
        val lookLength = ByteArray(1 shl LOOKAHEAD)
        val lookSymbol = ShortArray(1 shl LOOKAHEAD)

        init {
            val sizes = IntArray(values.size)
            var k = 0
            for (l in 1..16) repeat(bits[l]) { sizes[k++] = l }
            val codes = IntArray(values.size)
            var code = 0
            var si = if (values.isEmpty()) 0 else sizes[0]
            k = 0
            while (k < values.size) {
                while (k < values.size && sizes[k] == si) codes[k++] = code++
                // As in libjpeg: no code may be all ones.
                if (code >= (1 shl si)) fail("Bad Huffman table")
                code = code shl 1
                si++
            }
            k = 0
            for (l in 1..16) {
                if (bits[l] > 0) {
                    valueOffset[l] = k - codes[k]
                    k += bits[l]
                    maxCode[l] = codes[k - 1]
                } else {
                    maxCode[l] = -1
                }
            }
            maxCode[17] = Int.MAX_VALUE
            for (i in values.indices) {
                val l = sizes[i]
                if (l <= LOOKAHEAD) {
                    val shift = LOOKAHEAD - l
                    val base = codes[i] shl shift
                    for (j in 0 until (1 shl shift)) {
                        lookLength[base + j] = l.toByte()
                        lookSymbol[base + j] = values[i].toShort()
                    }
                }
            }
        }

        fun slowDecode(reader: BitReader): Int {
            var code = reader.bits(1)
            var l = 1
            while (code > maxCode[l]) {
                code = (code shl 1) or reader.bits(1)
                l++
                if (l > 16) fail("Invalid Huffman code")
            }
            return values[code + valueOffset[l]]
        }

        companion object {
            const val LOOKAHEAD = 9
        }
    }

    /** Reads entropy-coded data, removing 0xFF00 stuffing and stopping at markers. */
    private class BitReader(private val buf: ByteBuffer, private var pos: Int) {
        private val limit = buf.limit()
        private var bitBuffer = 0L
        private var bitCount = 0
        private var atMarker = false

        private fun fill() {
            while (bitCount <= 56 && !atMarker) {
                if (pos >= limit) {
                    atMarker = true
                    return
                }
                val b = buf.get(pos).toInt() and 0xFF
                if (b == 0xFF) {
                    if (pos + 1 >= limit) {
                        atMarker = true
                        return
                    }
                    if (buf.get(pos + 1).toInt() != 0) {
                        atMarker = true
                        return
                    }
                    pos += 2
                } else {
                    pos++
                }
                bitBuffer = (bitBuffer shl 8) or b.toLong()
                bitCount += 8
            }
        }

        fun bits(n: Int): Int {
            if (n == 0) return 0
            if (bitCount < n) {
                fill()
                if (bitCount < n) fail("Entropy data ends early")
            }
            bitCount -= n
            return ((bitBuffer ushr bitCount) and ((1L shl n) - 1)).toInt()
        }

        fun decode(table: HuffDecoder): Int {
            if (bitCount < HuffDecoder.LOOKAHEAD) fill()
            if (bitCount >= HuffDecoder.LOOKAHEAD) {
                val look = ((bitBuffer ushr (bitCount - HuffDecoder.LOOKAHEAD)) and ((1L shl HuffDecoder.LOOKAHEAD) - 1)).toInt()
                val len = table.lookLength[look].toInt()
                if (len > 0) {
                    bitCount -= len
                    return table.lookSymbol[look].toInt()
                }
            }
            return table.slowDecode(this)
        }

        /** Consumes padding and the expected RSTn marker. */
        fun restart(number: Int) {
            skipToMarker()
            if (u8(buf, pos) != 0xFF) fail("Missing restart marker")
            while (pos < limit && u8(buf, pos) == 0xFF) pos++
            if (pos >= limit || u8(buf, pos) != 0xD0 + number) fail("Wrong restart marker")
            pos++
            bitBuffer = 0
            bitCount = 0
            atMarker = false
        }

        /** Discards padding after the last MCU and returns the position of the next marker. */
        fun endOfScan(): Int {
            skipToMarker()
            return pos
        }

        /**
         * After the last block of an interval only padding (< 8 bits) may remain before the
         * marker. Anything more means our block count disagrees with the file, so we refuse
         * rather than drop data; this also cross-checks the MCU arithmetic on every image.
         */
        private fun skipToMarker() {
            fill()
            if (!atMarker || bitCount >= 8) fail("Unexpected data at end of entropy-coded segment")
            bitBuffer = 0
            bitCount = 0
        }
    }

    // --- Symbol consumers --------------------------------------------------------------------

    private interface SymbolSink {
        /** [component] is the index of the frame component the block belongs to. */
        fun dc(table: Int, component: Int, symbol: Int, bits: Int)
        fun ac(table: Int, symbol: Int, bits: Int)
        fun restart(number: Int)
    }

    /** Value of a DC difference from its category [s] and [bits] (ITU T.81 F.2.2.1 EXTEND). */
    private fun extend(bits: Int, s: Int): Int =
        if (s == 0) 0 else if (bits < (1 shl (s - 1))) bits - (1 shl s) + 1 else bits

    private fun category(value: Int): Int = if (value == 0) 0 else 32 - Integer.numberOfLeadingZeros(Math.abs(value))

    private class Hash {
        var value = -0x340d631b7bdddcdbL // FNV offset basis
            private set

        fun add(v: Int) {
            value = (value xor v.toLong()) * 0x100000001b3L
        }

        fun addRange(buf: ByteBuffer, from: Int, to: Int) {
            add(to - from)
            for (i in from until to) add(buf.get(i).toInt())
        }

        fun addSegment(marker: Int, buf: ByteBuffer, from: Int, to: Int) {
            add(0x10000 or marker)
            addRange(buf, from, to)
        }
    }

    /**
     * Hashes the quantized coefficients themselves: absolute DC values (so the hash does not
     * depend on restart intervals) and the AC run/size symbols with their magnitude bits.
     */
    private class HashSink(private val hash: Hash) : SymbolSink {
        private val predictor = IntArray(4)

        override fun dc(table: Int, component: Int, symbol: Int, bits: Int) {
            predictor[component] += extend(bits, symbol)
            hash.add(0x3000 or component)
            hash.add(predictor[component])
        }

        override fun ac(table: Int, symbol: Int, bits: Int) {
            hash.add(0x1000 or symbol)
            hash.add(bits)
        }

        override fun restart(number: Int) = predictor.fill(0)
    }

    private class TeeSink(private val a: SymbolSink, private val b: SymbolSink) : SymbolSink {
        override fun dc(table: Int, component: Int, symbol: Int, bits: Int) {
            a.dc(table, component, symbol, bits)
            b.dc(table, component, symbol, bits)
        }

        override fun ac(table: Int, symbol: Int, bits: Int) {
            a.ac(table, symbol, bits)
            b.ac(table, symbol, bits)
        }

        override fun restart(number: Int) {
            a.restart(number)
            b.restart(number)
        }
    }

    /**
     * Removes restart intervals: DC differences are re-derived from the absolute DC values as if
     * the predictor were never reset, and restart events are not passed on.
     */
    private class DcRewriter(private val target: SymbolSink) : SymbolSink {
        private val original = IntArray(4)
        private val rewritten = IntArray(4)

        override fun dc(table: Int, component: Int, symbol: Int, bits: Int) {
            val value = original[component] + extend(bits, symbol)
            original[component] = value
            val diff = value - rewritten[component]
            rewritten[component] = value
            val s = category(diff)
            if (s > 11) fail("DC difference out of range")
            target.dc(table, component, s, if (diff >= 0) diff else diff + (1 shl s) - 1)
        }

        override fun ac(table: Int, symbol: Int, bits: Int) = target.ac(table, symbol, bits)

        override fun restart(number: Int) = original.fill(0)
    }

    private class Tables(val dc: Array<HuffEncoder?>, val ac: Array<HuffEncoder?>)

    private class StatsSink : SymbolSink {
        private val dcFreq = Array(4) { LongArray(257) }
        private val acFreq = Array(4) { LongArray(257) }
        private val dcUsed = BooleanArray(4)
        private val acUsed = BooleanArray(4)

        override fun dc(table: Int, component: Int, symbol: Int, bits: Int) {
            dcFreq[table][symbol]++
            dcUsed[table] = true
        }

        override fun ac(table: Int, symbol: Int, bits: Int) {
            acFreq[table][symbol]++
            acUsed[table] = true
        }

        override fun restart(number: Int) = Unit

        fun buildTables() = Tables(
            Array(4) { if (dcUsed[it]) HuffEncoder.optimal(dcFreq[it]) else null },
            Array(4) { if (acUsed[it]) HuffEncoder.optimal(acFreq[it]) else null },
        )
    }

    private class EncodeSink(private val writer: SegmentWriter, private val tables: Tables) : SymbolSink {
        override fun dc(table: Int, component: Int, symbol: Int, bits: Int) {
            val t = tables.dc[table]!!
            writer.putBits(t.code[symbol], t.size[symbol])
            if (symbol > 0) writer.putBits(bits, symbol)
        }

        override fun ac(table: Int, symbol: Int, bits: Int) {
            val t = tables.ac[table]!!
            writer.putBits(t.code[symbol], t.size[symbol])
            val size = symbol and 15
            if (size > 0) writer.putBits(bits, size)
        }

        override fun restart(number: Int) = Unit // restart markers are not written

        fun finish() = writer.padToByte()
    }

    // --- Huffman table construction (ITU T.81 Annex K.2, as in libjpeg) --------------------

    private class HuffEncoder(val bits: IntArray, val values: IntArray) {
        val code = IntArray(256)
        val size = IntArray(256)

        init {
            var k = 0
            var c = 0
            for (l in 1..16) {
                repeat(bits[l]) {
                    code[values[k]] = c++
                    size[values[k]] = l
                    k++
                }
                c = c shl 1
            }
        }

        companion object {
            fun optimal(frequencies: LongArray): HuffEncoder {
                var freq = frequencies.copyOf(257)
                while (true) {
                    build(freq)?.let { return it }
                    // Code lengths overflowed (pathological distribution): flatten and retry.
                    freq = LongArray(257) { i -> if (frequencies[i] > 0) maxOf(1L, freq[i] / 2) else 0L }
                }
            }

            private fun build(frequencies: LongArray): HuffEncoder? {
                val maxLength = 32
                val freq = frequencies.copyOf(257)
                freq[256] = 1 // reserved so that no real code is all ones
                val codeSize = IntArray(257)
                val others = IntArray(257) { -1 }
                while (true) {
                    var c1 = -1
                    var v = Long.MAX_VALUE
                    for (i in 0..256) if (freq[i] != 0L && freq[i] <= v) { v = freq[i]; c1 = i }
                    var c2 = -1
                    v = Long.MAX_VALUE
                    for (i in 0..256) if (freq[i] != 0L && freq[i] <= v && i != c1) { v = freq[i]; c2 = i }
                    if (c2 < 0) break
                    freq[c1] += freq[c2]
                    freq[c2] = 0
                    codeSize[c1]++
                    var c = c1
                    while (others[c] >= 0) { c = others[c]; codeSize[c]++ }
                    others[c] = c2
                    codeSize[c2]++
                    c = c2
                    while (others[c] >= 0) { c = others[c]; codeSize[c]++ }
                }
                val bits = IntArray(maxLength + 1)
                for (i in 0..256) {
                    if (codeSize[i] > 0) {
                        if (codeSize[i] > maxLength) return null
                        bits[codeSize[i]]++
                    }
                }
                var i = maxLength
                while (i > 16) {
                    while (bits[i] > 0) {
                        var j = i - 2
                        while (bits[j] == 0) j--
                        bits[i] -= 2
                        bits[i - 1]++
                        bits[j + 1] += 2
                        bits[j]--
                    }
                    i--
                }
                while (bits[i] == 0) i--
                bits[i]-- // remove the reserved code point
                val values = ArrayList<Int>()
                for (len in 1..maxLength) for (s in 0..255) if (codeSize[s] == len) values.add(s)
                return HuffEncoder(bits.copyOf(17), values.toIntArray())
            }
        }
    }

    // --- Output ----------------------------------------------------------------------------

    private class SegmentWriter(private val out: OutputStream) {
        private val buffer = ByteArray(64 * 1024)
        private var count = 0
        private var acc = 0L
        private var accBits = 0

        private fun byte(b: Int) {
            if (count == buffer.size) flush()
            buffer[count++] = b.toByte()
        }

        fun flush() {
            out.write(buffer, 0, count)
            count = 0
        }

        fun marker(m: Int) {
            byte(0xFF)
            byte(m)
        }

        fun segment(marker: Int, buf: ByteBuffer, start: Int, end: Int) {
            marker(marker)
            val length = end - start + 2
            byte(length ushr 8)
            byte(length and 0xFF)
            raw(buf, start, end)
        }

        fun raw(buf: ByteBuffer, start: Int, end: Int) {
            for (i in start until end) byte(buf.get(i).toInt())
        }

        fun huffmanTables(tables: Tables) {
            var length = 2
            val entries = ArrayList<Triple<Int, Int, HuffEncoder>>()
            for (id in 0..3) tables.dc[id]?.let { entries.add(Triple(0, id, it)) }
            for (id in 0..3) tables.ac[id]?.let { entries.add(Triple(1, id, it)) }
            for (e in entries) length += 17 + e.third.values.size
            marker(0xC4)
            byte(length ushr 8)
            byte(length and 0xFF)
            for ((cls, id, table) in entries) {
                byte((cls shl 4) or id)
                for (l in 1..16) byte(table.bits[l])
                for (v in table.values) byte(v)
            }
        }

        fun putBits(value: Int, length: Int) {
            acc = (acc shl length) or (value.toLong() and ((1L shl length) - 1))
            accBits += length
            while (accBits >= 8) {
                accBits -= 8
                val b = ((acc ushr accBits) and 0xFF).toInt()
                byte(b)
                if (b == 0xFF) byte(0)
            }
        }

        fun padToByte() {
            if (accBits > 0) putBits((1 shl (8 - accBits)) - 1, 8 - accBits)
            acc = 0
        }
    }
}
