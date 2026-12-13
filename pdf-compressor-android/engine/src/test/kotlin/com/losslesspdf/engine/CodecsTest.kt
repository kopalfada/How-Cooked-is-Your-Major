package com.losslesspdf.engine

import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.filter.FilterFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

class CodecsTest {
    private val samples: List<ByteArray> = listOf(
        ByteArray(0),
        byteArrayOf(42),
        ByteArray(10_000) { 7 },
        Random(1).nextBytes(50_000),
        // Repetitive data with long matches, which fills the LZW table and forces resets.
        ByteArray(300_000) { i -> ((i / 3) % 251 + (i % 17)).toByte() },
        "BT /F1 12 Tf 72 712 Td (Hello, world) Tj ET\n".repeat(2_000).toByteArray(),
    )

    private fun pdfboxEncode(filter: COSName, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        FilterFactory.INSTANCE.getFilter(filter).encode(ByteArrayInputStream(data), out, COSDictionary(), 0)
        return out.toByteArray()
    }

    private fun readAll(input: InputStream): ByteArray = input.use { it.readBytes() }

    @Test
    fun lzwMatchesPdfbox() {
        for (s in samples) {
            val encoded = pdfboxEncode(COSName.LZW_DECODE, s)
            assertContentEquals(s, readAll(LzwInputStream(ByteArrayInputStream(encoded), 1)))
        }
    }

    @Test
    fun ascii85MatchesPdfbox() {
        for (s in samples) {
            val encoded = pdfboxEncode(COSName.ASCII85_DECODE, s)
            assertContentEquals(s, readAll(Ascii85InputStream(ByteArrayInputStream(encoded))))
        }
    }

    @Test
    fun asciiHexMatchesPdfbox() {
        for (s in samples) {
            val encoded = pdfboxEncode(COSName.ASCII_HEX_DECODE, s)
            assertContentEquals(s, readAll(AsciiHexInputStream(ByteArrayInputStream(encoded))))
        }
        // Odd number of digits: the last one is padded with 0.
        assertContentEquals(byteArrayOf(0xAB.toByte(), 0xC0.toByte()), readAll(AsciiHexInputStream("a b\nC>".byteInputStream())))
    }

    @Test
    fun runLengthMatchesPdfbox() {
        for (s in samples) {
            val encoded = pdfboxEncode(COSName.RUN_LENGTH_DECODE, s)
            assertContentEquals(s, readAll(RunLengthInputStream(ByteArrayInputStream(encoded))))
        }
    }

    @Test
    fun flateRoundTripAndStrictness() {
        val data = samples[5]
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, Deflater(6)).use { it.write(data) }
        val encoded = out.toByteArray()
        assertContentEquals(data, readAll(StrictInflaterInputStream(ByteArrayInputStream(encoded))))
        val truncated = encoded.copyOf(encoded.size / 2)
        assertFailsWith<UnsupportedDataException> { readAll(StrictInflaterInputStream(ByteArrayInputStream(truncated))) }
        val corrupt = encoded.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        assertFailsWith<UnsupportedDataException> { readAll(StrictInflaterInputStream(ByteArrayInputStream(corrupt))) }
    }

    @Test
    fun pngPredictorDecodesBackWithPdfbox() {
        val rnd = Random(7)
        for ((colors, bpc, width) in listOf(Triple(3, 8, 101), Triple(1, 8, 64), Triple(4, 8, 33), Triple(1, 16, 50), Triple(1, 1, 75), Triple(3, 4, 21))) {
            val rowBytes = (width * colors * bpc + 7) / 8
            val height = 37
            val raw = ByteArray(rowBytes * height) { i -> ((i % rowBytes) / 3 + (i / rowBytes) * 2 + rnd.nextInt(3)).toByte() }
            val compressed = ByteArrayOutputStream()
            val deflater = Deflater(9)
            PngPredictorOutputStream(DeflaterOutputStream(compressed, deflater), rowBytes, maxOf(1, (colors * bpc + 7) / 8)).use { it.write(raw) }
            deflater.end()
            val streamDict = COSDictionary().apply {
                // PDFBox only honours /DecodeParms when /Filter is present too.
                setItem(COSName.FILTER, COSName.FLATE_DECODE)
                setItem(COSName.DECODE_PARMS, PredictorParams(15, colors, bpc, width).toCOS())
            }
            val decoded = ByteArrayOutputStream()
            FilterFactory.INSTANCE.getFilter(COSName.FLATE_DECODE)
                .decode(ByteArrayInputStream(compressed.toByteArray()), decoded, streamDict, 0)
            assertContentEquals(raw, decoded.toByteArray(), "colors=$colors bpc=$bpc width=$width")
        }
    }
}
