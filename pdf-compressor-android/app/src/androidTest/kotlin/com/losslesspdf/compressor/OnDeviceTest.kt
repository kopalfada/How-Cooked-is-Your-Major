package com.losslesspdf.compressor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.losslesspdf.engine.CompressionReport
import com.losslesspdf.engine.PdfCompressor
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Runs the engine on Android's runtime (ART), where PDFBox has no java.awt / javax.imageio,
 * and checks that the output renders exactly like the input with Android's own PDF renderer.
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir = File(context.filesDir, "test").apply { deleteRecursively(); mkdirs() }

    @Test
    fun engineCompressesLosslesslyOnDevice() {
        val input = File(dir, "input.pdf")
        val output = File(dir, "output.pdf")
        val jpeg = buildTestPdf(input, pages = 3)
        val report = PdfCompressor().compress(input, output, File(dir, "work"))
        Log.i(TAG, "on-device report: $report")
        assertTrue("output should be smaller: $report", report.isSmaller)
        assertEquals(3, report.pageCount)
        assertTrue("JPEGs optimized: $report", report.jpegsOptimized >= 1)
        assertTrue("duplicates merged: $report", report.duplicatesMerged >= 2)
        assertEquals(output.length(), report.compressedSize)

        assertSameRendering(input, output)

        // The JPEG inside the output must decode to exactly the same pixels.
        val original = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        Loader.loadPDF(output).use { doc ->
            for (page in doc.pages) {
                val xobjects = page.cosObject.getCOSDictionary(COSName.RESOURCES).getCOSDictionary(COSName.XOBJECT)
                val image = xobjects.getDictionaryObject(COSName.getPDFName("Im0")) as COSStream
                val bytes = image.createRawInputStream().use { it.readBytes() }
                assertTrue("JPEG should have been repacked", bytes.size < jpeg.size)
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                assertNotNull(decoded)
                assertTrue("JPEG pixels must be identical", original.sameAs(decoded))
            }
        }
    }

    @Test
    fun jobManagerRunsFromUri() {
        val input = File(dir, "shared.pdf")
        buildTestPdf(input, pages = 2)
        JobManager.pick(Uri.fromFile(input))
        waitFor { JobManager.state.value.picked?.name == "shared.pdf" }
        assertEquals(input.length(), JobManager.state.value.picked!!.size)
        JobManager.start()
        waitFor { JobManager.state.value.job !is JobState.Running }
        val job = JobManager.state.value.job
        assertTrue("job should finish, got $job", job is JobState.Finished)
        val output = (job as JobState.Finished).output
        assertNotNull(output)
        assertEquals("shared-compressed.pdf", output!!.name)
        assertSameRendering(input, output)
        JobManager.reset()
    }

    /**
     * Optional large-file run: copy a PDF into the app's files/test-input folder and pass
     * `-e bigPdf <name>` to the instrumentation. Skipped otherwise.
     */
    @Test
    fun largeFileIfProvided() {
        val name = InstrumentationRegistry.getArguments().getString("bigPdf") ?: return
        val input = File(context.filesDir, "test-input/$name")
        assertTrue("missing $input", input.exists())
        val output = File(dir, "big-out.pdf")
        val started = System.nanoTime()
        var lastLogged = -1
        val report: CompressionReport = PdfCompressor().compress(input, output, File(dir, "work"), progress = { stage, f ->
            val pct = (f * 100).toInt()
            if (pct / 10 != lastLogged) {
                lastLogged = pct / 10
                Log.i(TAG, "big: ${stage.label} $pct% after ${(System.nanoTime() - started) / 1_000_000} ms")
            }
        })
        Log.i(TAG, "big report: $report maxHeap=${Runtime.getRuntime().maxMemory() shr 20} MB")
        assertTrue(report.isSmaller)
        assertSameRendering(input, output, onlyPages = listOf(0, 1, 2, 3, 4, report.pageCount - 1))
        output.delete()
    }

    @Test
    fun mainScreenStarts() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    private fun waitFor(timeoutMs: Long = 120_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out" }
            Thread.sleep(50)
        }
    }

    private fun assertSameRendering(a: File, b: File, onlyPages: List<Int>? = null) {
        ParcelFileDescriptor.open(a, ParcelFileDescriptor.MODE_READ_ONLY).use { fa ->
            ParcelFileDescriptor.open(b, ParcelFileDescriptor.MODE_READ_ONLY).use { fb ->
                PdfRenderer(fa).use { ra ->
                    PdfRenderer(fb).use { rb ->
                        assertEquals(ra.pageCount, rb.pageCount)
                        for (i in onlyPages ?: (0 until ra.pageCount).toList()) {
                            val x = render(ra, i)
                            val y = render(rb, i)
                            assertTrue("page $i renders differently", x.sameAs(y))
                        }
                    }
                }
            }
        }
    }

    private fun render(renderer: PdfRenderer, index: Int): Bitmap = renderer.openPage(index).use { page ->
        val bitmap = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap
    }

    /**
     * Writes an uncompressed PDF with a text line, an Android-encoded JPEG (repeated on every
     * page as separate objects) and a raw RGB image on each page. Returns the JPEG bytes.
     */
    private fun buildTestPdf(file: File, pages: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 200, Bitmap.Config.ARGB_8888)
        for (y in 0 until 200) for (x in 0 until 320) {
            bitmap.setPixel(x, y, Color.rgb((x * 255) / 319, (y * 255) / 199, ((x xor y) * 7) and 255))
        }
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val raw = ByteArray(64 * 64 * 3) { i -> val p = i / 3; if (i % 3 == 0) (p % 64 * 4).toByte() else (p / 64 * 4).toByte() }

        PDDocument().use { doc ->
            val cos = doc.document
            val font = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setName(COSName.BASE_FONT, "Helvetica")
            }
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                fun image(width: Int, height: Int, data: ByteArray, filter: COSName?): COSStream =
                    cos.createCOSStream().apply {
                        setItem(COSName.TYPE, COSName.XOBJECT)
                        setItem(COSName.SUBTYPE, COSName.IMAGE)
                        setInt(COSName.WIDTH, width)
                        setInt(COSName.HEIGHT, height)
                        setItem(COSName.COLORSPACE, COSName.DEVICERGB)
                        setInt(COSName.BITS_PER_COMPONENT, 8)
                        if (filter != null) setItem(COSName.FILTER, filter)
                        createRawOutputStream().use { it.write(data) }
                    }
                val xobjects = COSDictionary().apply {
                    setItem(COSName.getPDFName("Im0"), image(320, 200, jpeg, COSName.DCT_DECODE))
                    setItem(COSName.getPDFName("Im1"), image(64, 64, raw, null))
                }
                val resources = COSDictionary().apply {
                    setItem(COSName.XOBJECT, xobjects)
                    setItem(COSName.FONT, COSDictionary().apply { setItem(COSName.getPDFName("F1"), font) })
                }
                page.cosObject.setItem(COSName.RESOURCES, resources)
                val content = "q 320 0 0 200 50 560 cm /Im0 Do Q q 128 0 0 128 400 600 cm /Im1 Do Q " +
                    "BT /F1 24 Tf 50 480 Td (Page ${index + 1} of the on-device test) Tj ET"
                val contents = cos.createCOSStream().apply { createRawOutputStream().use { it.write(content.toByteArray()) } }
                page.cosObject.setItem(COSName.CONTENTS, contents)
            }
            doc.save(file, CompressParameters.NO_COMPRESSION)
        }
        return jpeg
    }

    private companion object {
        const val TAG = "OnDeviceTest"
    }
}
