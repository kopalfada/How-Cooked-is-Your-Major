package com.losslesspdf.engine

import org.w3c.dom.Element
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageTypeSpecifier
import javax.imageio.ImageWriteParam
import javax.imageio.metadata.IIOMetadata
import javax.imageio.plugins.jpeg.JPEGImageWriteParam
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JpegOptimizerTest {

    private fun testImage(width: Int, height: Int, type: Int, seed: Int): BufferedImage {
        val rnd = Random(seed)
        val img = BufferedImage(width, height, type)
        for (y in 0 until height) for (x in 0 until width) {
            val r = (x * 255 / width + rnd.nextInt(-20, 20)).coerceIn(0, 255)
            val g = (y * 255 / height).coerceIn(0, 255)
            val b = ((x xor y) and 0xFF)
            img.setRGB(x, y, (r shl 16) or (g shl 8) or b)
        }
        return img
    }

    private fun writeJpeg(img: BufferedImage, quality: Float, restartInterval: Int? = null, optimize: Boolean = false): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val param = writer.defaultWriteParam as JPEGImageWriteParam
        param.compressionMode = ImageWriteParam.MODE_EXPLICIT
        param.compressionQuality = quality
        param.optimizeHuffmanTables = optimize
        val metadata: IIOMetadata = writer.getDefaultImageMetadata(ImageTypeSpecifier.createFromRenderedImage(img), param)
        if (restartInterval != null) {
            val format = "javax_imageio_jpeg_image_1.0"
            val root = metadata.getAsTree(format) as Element
            val markers = root.getElementsByTagName("markerSequence").item(0) as Element
            val dri = javax.imageio.metadata.IIOMetadataNode("dri")
            dri.setAttribute("interval", restartInterval.toString())
            markers.insertBefore(dri, markers.firstChild)
            metadata.setFromTree(format, root)
        }
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            writer.write(null, IIOImage(img, null, metadata), param)
        }
        writer.dispose()
        return out.toByteArray()
    }

    private fun pixels(jpeg: ByteArray): IntArray {
        val img = ImageIO.read(ByteArrayInputStream(jpeg))
        return img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
    }

    private fun optimize(jpeg: ByteArray): ByteArray? {
        val out = ByteArrayOutputStream()
        val outcome = JpegOptimizer.optimize(ByteBuffer.wrap(jpeg), out, null) ?: return null
        val result = out.toByteArray()
        assertEquals(outcome.contentHash, JpegOptimizer.contentHash(ByteBuffer.wrap(result)), "content hash after re-encoding")
        return result
    }

    private fun assertLossless(original: ByteArray, expectSmaller: Boolean = true) {
        val optimized = assertNotNull(optimize(original))
        if (expectSmaller) assertTrue(optimized.size < original.size, "expected ${optimized.size} < ${original.size}")
        assertContentEquals(pixels(original), pixels(optimized))
    }

    @Test
    fun colorBaselineOddSize() = assertLossless(writeJpeg(testImage(333, 217, BufferedImage.TYPE_INT_RGB, 1), 0.85f))

    @Test
    fun grayscale() = assertLossless(writeJpeg(testImage(160, 99, BufferedImage.TYPE_BYTE_GRAY, 2), 0.9f))

    @Test
    fun restartIntervals() {
        for (interval in listOf(1, 3, 7, 64)) {
            assertLossless(writeJpeg(testImage(250, 130, BufferedImage.TYPE_INT_RGB, interval), 0.8f, restartInterval = interval))
        }
    }

    @Test
    fun tinyImages() {
        for ((w, h) in listOf(1 to 1, 8 to 8, 9 to 17, 16 to 1)) {
            assertLossless(writeJpeg(testImage(w, h, BufferedImage.TYPE_INT_RGB, w * h), 0.95f), expectSmaller = false)
        }
    }

    @Test
    fun alreadyOptimizedStaysLossless() =
        assertLossless(writeJpeg(testImage(200, 120, BufferedImage.TYPE_INT_RGB, 5), 0.9f, optimize = true), expectSmaller = false)

    @Test
    fun truncatedJpegIsLeftAlone() {
        val jpeg = writeJpeg(testImage(200, 120, BufferedImage.TYPE_INT_RGB, 6), 0.9f)
        assertNull(optimize(jpeg.copyOf(jpeg.size - 200)))
        assertNull(optimize(jpeg.copyOf(10)))
        assertNull(optimize(ByteArray(100)))
    }

    @Test
    fun corruptEntropyDataIsLeftAloneOrDecodesIdentically() {
        val jpeg = writeJpeg(testImage(120, 80, BufferedImage.TYPE_INT_RGB, 9), 0.9f)
        val rnd = Random(3)
        repeat(30) {
            val damaged = jpeg.copyOf()
            val at = jpeg.size / 2 + rnd.nextInt(-200, 200)
            damaged[at] = rnd.nextInt(256).toByte()
            val result = optimize(damaged)
            // Either refused, or (if the damage still parses as a valid stream) bit-exact.
            if (result != null) {
                val before = runCatching { pixels(damaged) }.getOrNull()
                if (before != null) assertContentEquals(before, pixels(result))
            }
        }
    }
}
