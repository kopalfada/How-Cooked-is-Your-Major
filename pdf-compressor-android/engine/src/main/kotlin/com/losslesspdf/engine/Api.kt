package com.losslesspdf.engine

/**
 * What the compressor is allowed to do. Every transformation it performs is lossless: the
 * decoded content of every stream (text, vector graphics, image pixels) stays bit-for-bit
 * identical. The `remove*` switches drop data that is never drawn on the page.
 */
data class CompressionOptions(
    /** Re-encode JPEG images with optimal Huffman tables and drop their non-visual metadata. */
    val optimizeJpegs: Boolean = true,
    /** Drop embedded page thumbnails (/Thumb). Viewers build their own previews. */
    val removeThumbnails: Boolean = true,
    /** Drop /PieceInfo: private editing data stored by Illustrator, InDesign and similar. */
    val removePrivateAppData: Boolean = false,
    /** Drop the document information dictionary and XMP metadata. Ignored for PDF/A files. */
    val removeMetadata: Boolean = false,
    /** Process digitally signed PDFs. Rewriting the file invalidates the signatures. */
    val allowSigned: Boolean = false,
    /** Pack small objects into compressed object streams (PDF 1.5+). Disabled for PDF/A-1. */
    val useObjectStreams: Boolean = true,
    /** Worker threads used to re-encode streams. */
    val threads: Int = defaultThreadCount(),
    /** Upper bound for keeping one stream in memory while it is processed; larger ones spill to
     *  disk. The engine lowers it further when the heap is small. */
    val inMemoryLimitBytes: Int = 4 shl 20,
) {
    companion object {
        fun defaultThreadCount(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    }
}

enum class Stage(val label: String) {
    READING("Reading PDF"),
    CLEANING("Analyzing structure"),
    OPTIMIZING("Re-encoding streams"),
    DEDUPLICATING("Merging duplicates"),
    WRITING("Writing compressed PDF"),
    VERIFYING("Verifying output"),
}

fun interface ProgressListener {
    /** [fraction] is the overall progress, from 0.0 to 1.0. */
    fun onProgress(stage: Stage, fraction: Double)
}

fun interface CancellationSignal {
    fun isCancelled(): Boolean
}

class CompressionCancelledException : java.util.concurrent.CancellationException("Compression was cancelled")

class PdfCompressionException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason { NOT_A_PDF, ENCRYPTED, SIGNED, DAMAGED, INTERNAL }
}

data class CompressionReport(
    val originalSize: Long,
    val compressedSize: Long,
    val pageCount: Int,
    /** Streams whose encoding was replaced by a smaller lossless encoding. */
    val streamsRecompressed: Int,
    /** Raw images that got smaller with PNG row prediction. */
    val imagesPredicted: Int,
    /** JPEG images re-encoded with optimal Huffman tables or stripped of metadata. */
    val jpegsOptimized: Int,
    /** Identical images, fonts and other objects stored only once. */
    val duplicatesMerged: Int,
    val thumbnailsRemoved: Int,
    val usedObjectStreams: Boolean,
    val notes: List<String>,
    val elapsedMillis: Long,
) {
    val savedBytes: Long get() = originalSize - compressedSize
    val isSmaller: Boolean get() = compressedSize < originalSize
    val savedFraction: Double get() = if (originalSize > 0) savedBytes.toDouble() / originalSize else 0.0
}
