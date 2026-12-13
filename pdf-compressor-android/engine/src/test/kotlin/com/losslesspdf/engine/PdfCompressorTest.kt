package com.losslesspdf.engine

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PdfCompressorTest {
    private val dir: File = Files.createTempDirectory("compressor-test").toFile()

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun image(seed: Int): BufferedImage {
        val img = BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until 200) for (x in 0 until 320) img.setRGB(x, y, ((x + seed) * 0x010203 + y * 0x000301) and 0xFFFFFF)
        return img
    }

    private fun jpegBytes(img: BufferedImage): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(img, "jpeg", it) }.toByteArray()

    /** A PDF with text, JPEGs, a lossless image, and the same JPEG embedded twice. */
    private fun buildSample(file: File, protect: Boolean = false) {
        PDDocument().use { doc ->
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            for (p in 0 until 3) {
                val page = PDPage()
                doc.addPage(page)
                val jpeg = JPEGFactory.createFromByteArray(doc, jpegBytes(image(p % 2)))
                val lossless = LosslessFactory.createFromImage(doc, image(10 + p))
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, false).use { cs ->
                    cs.beginText()
                    cs.setFont(font, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("Page ${p + 1} of the sample document")
                    cs.endText()
                    cs.drawImage(jpeg, 50f, 400f)
                    cs.drawImage(lossless, 50f, 150f)
                }
            }
            if (protect) doc.protect(StandardProtectionPolicy("owner", "", AccessPermission()))
            doc.save(file, CompressParameters.NO_COMPRESSION)
        }
    }

    private fun decodedImages(file: File): List<IntArray> = Loader.loadPDF(file).use { doc ->
        doc.pages.flatMap { page ->
            page.resources.xObjectNames.map { name ->
                val img = (page.resources.getXObject(name) as PDImageXObject).image
                img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
            }
        }
    }

    @Test
    fun compressesLosslessly() {
        val input = File(dir, "in.pdf").also { buildSample(it) }
        val output = File(dir, "out.pdf")
        val stages = mutableListOf<Stage>()
        val report = PdfCompressor().compress(input, output, File(dir, "work"), progress = { stage, _ -> stages += stage })
        assertTrue(report.isSmaller, "expected a smaller file: $report")
        assertEquals(3, report.pageCount)
        assertTrue(report.duplicatesMerged >= 1, "the repeated JPEG should be merged: $report")
        assertTrue(report.jpegsOptimized >= 1, "JPEGs should be optimized: $report")
        assertEquals(Stage.VERIFYING, stages.last())
        val before = decodedImages(input)
        val after = decodedImages(output)
        assertEquals(before.size, after.size)
        before.zip(after).forEach { (a, b) -> assertContentEquals(a, b) }
        Loader.loadPDF(output).use { assertEquals(3, it.numberOfPages) }
    }

    @Test
    fun refusesEncryptedFiles() {
        val input = File(dir, "enc.pdf").also { buildSample(it, protect = true) }
        val e = assertFailsWith<PdfCompressionException> {
            PdfCompressor().compress(input, File(dir, "out.pdf"), File(dir, "work"))
        }
        assertEquals(PdfCompressionException.Reason.ENCRYPTED, e.reason)
        assertTrue(!File(dir, "out.pdf").exists())
    }

    @Test
    fun refusesNonPdf() {
        val input = File(dir, "x.pdf").also { it.writeText("just text") }
        val e = assertFailsWith<PdfCompressionException> {
            PdfCompressor().compress(input, File(dir, "out.pdf"), File(dir, "work"))
        }
        assertEquals(PdfCompressionException.Reason.NOT_A_PDF, e.reason)
    }

    @Test
    fun cancellationStopsWork() {
        val input = File(dir, "in.pdf").also { buildSample(it) }
        assertFailsWith<CompressionCancelledException> {
            PdfCompressor().compress(input, File(dir, "out.pdf"), File(dir, "work"), cancel = { true })
        }
        assertTrue(!File(dir, "out.pdf").exists())
    }
}
