package com.losslesspdf.engine

import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSNull
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.filter.Filter
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.io.RandomAccessRead
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Lossless PDF compressor.
 *
 * Pipeline: load (streams stay on disk) -> safety checks -> optional cleanup -> merge duplicate
 * objects -> re-encode streams in parallel, keeping a new encoding only when it is smaller ->
 * merge again -> write with object streams and a compressed cross-reference stream -> reopen
 * the result and check its structure.
 */
class PdfCompressor(private val options: CompressionOptions = CompressionOptions()) {

    fun compress(
        input: File,
        output: File,
        workDir: File,
        progress: ProgressListener? = null,
        cancel: CancellationSignal? = null,
    ): CompressionReport = compress(ChannelRandomAccessRead.open(input), output, workDir, progress, cancel)

    /** Compresses [source] into [output]. Takes ownership of [source] and closes it. */
    fun compress(
        source: RandomAccessRead,
        output: File,
        workDir: File,
        progress: ProgressListener? = null,
        cancel: CancellationSignal? = null,
    ): CompressionReport {
        val started = System.nanoTime()
        val tracker = ProgressTracker(progress)
        workDir.mkdirs()
        var success = false
        try {
            val report = run(source, output, workDir, tracker, cancel, started)
            success = true
            return report
        } finally {
            source.close()
            if (!success) output.delete()
        }
    }

    private fun run(
        source: RandomAccessRead,
        output: File,
        workDir: File,
        tracker: ProgressTracker,
        cancel: CancellationSignal?,
        started: Long,
    ): CompressionReport {
        val originalSize = source.length()
        tracker.at(Stage.READING, 0.0)
        requirePdfHeader(source)
        // Object streams and the cross-reference stream are deflated by PDFBox itself.
        System.setProperty(Filter.SYSPROP_DEFLATELEVEL, "9")

        val notes = ArrayList<String>()
        val document = load(source, workDir)
        val pageCount: Int
        val expectedStreams: Int
        var streamsRecompressed = 0
        var imagesPredicted = 0
        var jpegsOptimized = 0
        var duplicates = 0
        var thumbnails = 0
        val usedObjectStreams: Boolean
        document.use { doc ->
            if (doc.isEncrypted) throw encrypted()
            val trailer = doc.document.trailer
            val root = trailer.getCOSDictionary(COSName.ROOT)
                ?: throw PdfCompressionException(PdfCompressionException.Reason.DAMAGED, "The PDF has no document catalog.")
            pageCount = pageCountOf(root)
            if (isSigned(root)) {
                if (!options.allowSigned) {
                    throw PdfCompressionException(
                        PdfCompressionException.Reason.SIGNED,
                        "This PDF is digitally signed. Compressing it would invalidate the signature, so it was left unchanged.",
                    )
                }
                notes += "The digital signature in this PDF is no longer valid after compression."
            }
            val pdfaPart = pdfaPart(root)
            tracker.at(Stage.CLEANING, 0.0)

            // 1. Optional cleanup of data that is never rendered.
            var graph = ObjectGraph.build(trailer, cancel)
            var removedSomething = false
            for (container in graph.containers) {
                if (container !is COSDictionary) continue
                if (options.removeThumbnails && container.getCOSName(COSName.TYPE) == COSName.PAGE &&
                    container.containsKey(COSName.THUMB)
                ) {
                    container.removeItem(COSName.THUMB)
                    thumbnails++
                    removedSomething = true
                }
                if (options.removePrivateAppData && container.containsKey(COSName.PIECE_INFO)) {
                    container.removeItem(COSName.PIECE_INFO)
                    removedSomething = true
                }
            }
            if (options.removeMetadata) {
                if (pdfaPart != null) {
                    notes += "Metadata was kept because this is a PDF/A file, which requires it."
                } else {
                    for (container in graph.containers) {
                        if (container is COSDictionary && container.containsKey(COSName.METADATA)) {
                            container.removeItem(COSName.METADATA)
                            removedSomething = true
                        }
                    }
                    if (trailer.containsKey(COSName.INFO)) {
                        trailer.removeItem(COSName.INFO)
                        removedSomething = true
                    }
                }
            }
            if (removedSomething) graph = ObjectGraph.build(trailer, cancel)

            // 2. Merge duplicates before re-encoding so each unique stream is processed once.
            tracker.at(Stage.DEDUPLICATING, 0.0)
            val deduplicator = Deduplicator(cancel)
            duplicates += deduplicator.run(graph)
            if (duplicates > 0) graph = ObjectGraph.build(trailer, cancel)

            // 3. Re-encode streams.
            val planner = StreamPlanner(options)
            val plans = graph.objects.entries
                .mapNotNull { (key, obj) -> (obj.getObject() as? COSStream)?.let { planner.plan(key, it) } }
                .sortedWith(compareBy({ it.key.number }, { it.key.generation }))
            val totalBytes = plans.sumOf { it.rawLength }.coerceAtLeast(1)
            var doneBytes = 0L
            tracker.at(Stage.OPTIMIZING, 0.0)
            // Size the pipeline to the heap we actually have (phones differ a lot). Each job in
            // flight holds up to four buffers (raw input + three candidate encodings); keep them
            // all within about a quarter of the heap. Anything bigger spills to temp files.
            val heap = Runtime.getRuntime().maxMemory()
            val threadCount = options.threads.coerceIn(1, (heap / (48L shl 20)).toInt().coerceAtLeast(1))
            val maxInFlight = threadCount * 2
            val memoryLimit = minOf(
                options.inMemoryLimitBytes.toLong(),
                (heap / 4 / (maxInFlight * 4 + 2)).coerceAtLeast(256L shl 10),
            ).toInt()
            val worker = StreamWorker(workDir, memoryLimit, cancel)
            val threadIds = AtomicInteger()
            val executor = Executors.newFixedThreadPool(threadCount) { r ->
                Thread(r, "pdf-worker-${threadIds.incrementAndGet()}").apply { isDaemon = true }
            }
            val completion = ExecutorCompletionService<Pair<StreamPlan, StreamResult?>>(executor)
            val pending = HashSet<Future<Pair<StreamPlan, StreamResult?>>>()

            fun apply(future: Future<Pair<StreamPlan, StreamResult?>>) {
                pending.remove(future)
                val (plan, result) = try {
                    future.get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
                doneBytes += plan.rawLength
                tracker.at(Stage.OPTIMIZING, doneBytes.toDouble() / totalBytes)
                if (result == null) return
                result.data.use { data -> writeResult(plan, result, data) }
                deduplicator.invalidate(plan.stream)
                streamsRecompressed++
                if (result.encoding == Encoding.FLATE_PNG) imagesPredicted++
                if (result.jpegOptimized) jpegsOptimized++
            }

            try {
                for (plan in plans) {
                    if (cancel?.isCancelled() == true) throw CompressionCancelledException()
                    while (true) apply(completion.poll() ?: break)
                    while (pending.size >= maxInFlight) apply(completion.take())
                    val raw = readRaw(plan.stream, workDir, memoryLimit)
                    if (raw == null) {
                        doneBytes += plan.rawLength
                        continue
                    }
                    pending += completion.submit {
                        raw.use { plan to worker.process(plan, it) }
                    }
                }
                while (pending.isNotEmpty()) apply(completion.take())
            } finally {
                executor.shutdownNow()
                // Results that were never applied (failure or cancellation) still own temp files.
                for (f in pending) {
                    try {
                        if (f.isDone && !f.isCancelled) f.get().second?.data?.close()
                    } catch (_: Exception) {
                    }
                }
            }

            // 4. Streams that became identical after re-encoding.
            tracker.at(Stage.DEDUPLICATING, 1.0)
            graph = ObjectGraph.build(trailer, cancel)
            val merged = deduplicator.run(graph)
            if (merged > 0) {
                duplicates += merged
                graph = ObjectGraph.build(trailer, cancel)
            }
            expectedStreams = graph.objects.values.count { it.getObject() is COSStream }

            // 5. Write.
            val parameters = when {
                pdfaPart == 1 -> {
                    notes += "PDF/A-1 file: object streams were not used, to keep it PDF/A-1 compliant."
                    CompressParameters.NO_COMPRESSION
                }
                !options.useObjectStreams -> CompressParameters.NO_COMPRESSION
                else -> CompressParameters.DEFAULT_COMPRESSION
            }
            usedObjectStreams = parameters !== CompressParameters.NO_COMPRESSION
            tracker.at(Stage.WRITING, 0.0)
            val estimate = (originalSize * 0.9).coerceAtLeast(1.0)
            FileOutputStream(output).use { fos ->
                val buffered = BufferedOutputStream(fos, 1 shl 20)
                val counting = ProgressOutputStream(buffered, cancel) { written ->
                    tracker.at(Stage.WRITING, (written / estimate).coerceAtMost(0.99))
                }
                doc.save(counting, parameters)
                counting.flush()
                fos.fd.sync()
            }
        }

        // 6. Verify the written file.
        tracker.at(Stage.VERIFYING, 0.0)
        verify(output, workDir, pageCount, expectedStreams, cancel)
        tracker.at(Stage.VERIFYING, 1.0)

        return CompressionReport(
            originalSize = originalSize,
            compressedSize = output.length(),
            pageCount = pageCount,
            streamsRecompressed = streamsRecompressed,
            imagesPredicted = imagesPredicted,
            jpegsOptimized = jpegsOptimized,
            duplicatesMerged = duplicates,
            thumbnailsRemoved = thumbnails,
            usedObjectStreams = usedObjectStreams,
            notes = notes,
            elapsedMillis = (System.nanoTime() - started) / 1_000_000,
        )
    }

    private fun load(source: RandomAccessRead, workDir: File): PDDocument {
        val cache = MemoryUsageSetting.setupMixed(16L shl 20).setTempDir(workDir).streamCache
        return try {
            Loader.loadPDF(source, "", null, null, cache)
        } catch (e: InvalidPasswordException) {
            throw encrypted()
        } catch (e: IOException) {
            throw PdfCompressionException(
                PdfCompressionException.Reason.DAMAGED,
                "This PDF could not be read; it may be damaged. (${e.message})",
                e,
            )
        }
    }

    private fun encrypted() = PdfCompressionException(
        PdfCompressionException.Reason.ENCRYPTED,
        "This PDF is password-protected or encrypted. Remove the protection first, then try again.",
    )

    private fun requirePdfHeader(source: RandomAccessRead) {
        val head = ByteArray(1024)
        source.seek(0)
        var n = 0
        while (n < head.size) {
            val r = source.read(head, n, head.size - n)
            if (r <= 0) break
            n += r
        }
        source.seek(0)
        val text = String(head, 0, n, Charsets.ISO_8859_1)
        if (!text.contains("%PDF-")) {
            throw PdfCompressionException(PdfCompressionException.Reason.NOT_A_PDF, "This file is not a PDF.")
        }
    }

    private fun readRaw(stream: COSStream, workDir: File, memoryLimit: Int): Blob? {
        val sink = BlobSink(workDir, memoryLimit)
        return try {
            stream.createRawInputStream().use { it.copyTo(sink, 64 * 1024) }
            sink.toBlob()
        } catch (e: IOException) {
            sink.discard()
            null // unreadable stream: leave it exactly as it is
        }
    }

    private fun writeResult(plan: StreamPlan, result: StreamResult, data: Blob) {
        val stream = plan.stream
        data.openStream().use { input ->
            stream.createRawOutputStream().use { input.copyTo(it, 64 * 1024) }
        }
        val names = ArrayList<COSBase>()
        val parms = ArrayList<COSBase?>()
        when (result.encoding) {
            Encoding.PLAIN -> Unit
            Encoding.FLATE, Encoding.FLATE_PNG -> {
                names += COSName.FLATE_DECODE
                parms += result.flateParms?.toCOS()
            }
        }
        names += plan.restFilters
        parms += plan.restParms
        stream.removeItem(COSName.DP)
        when {
            names.isEmpty() -> {
                stream.removeItem(COSName.FILTER)
                stream.removeItem(COSName.DECODE_PARMS)
            }
            names.size == 1 -> {
                stream.setItem(COSName.FILTER, names[0])
                val p = parms[0]
                if (p == null) stream.removeItem(COSName.DECODE_PARMS) else stream.setItem(COSName.DECODE_PARMS, p)
            }
            else -> {
                stream.setItem(COSName.FILTER, COSArray(names))
                if (parms.all { it == null }) {
                    stream.removeItem(COSName.DECODE_PARMS)
                } else {
                    stream.setItem(COSName.DECODE_PARMS, COSArray(parms.map { it ?: COSNull.NULL }))
                }
            }
        }
    }

    private fun verify(output: File, workDir: File, pageCount: Int, expectedStreams: Int, cancel: CancellationSignal?) {
        val cache = MemoryUsageSetting.setupMixed(8L shl 20).setTempDir(workDir).streamCache
        val failure = { detail: String ->
            PdfCompressionException(
                PdfCompressionException.Reason.INTERNAL,
                "The compressed file failed verification ($detail), so it was discarded.",
            )
        }
        try {
            Loader.loadPDF(ChannelRandomAccessRead.open(output), "", null, null, cache).use { doc ->
                val trailer = doc.document.trailer
                val root = trailer.getCOSDictionary(COSName.ROOT) ?: throw failure("no catalog")
                if (pageCountOf(root) != pageCount) throw failure("page count differs")
                val graph = ObjectGraph.build(trailer, cancel)
                val streams = graph.objects.values.count { it.getObject() is COSStream }
                if (streams != expectedStreams) throw failure("expected $expectedStreams streams, found $streams")
            }
        } catch (e: IOException) {
            throw failure(e.message ?: "unreadable")
        }
    }

    private fun pageCountOf(root: COSDictionary): Int =
        root.getCOSDictionary(COSName.PAGES)?.getInt(COSName.COUNT, -1) ?: -1

    /** True if the file carries a digital signature or usage-rights signature. */
    private fun isSigned(root: COSDictionary): Boolean {
        if (root.getCOSDictionary(COSName.PERMS) != null) return true
        val acroForm = root.getCOSDictionary(COSName.ACRO_FORM) ?: return false
        val fields = acroForm.getCOSArray(COSName.FIELDS) ?: return false
        val seen: MutableSet<COSBase> = Collections.newSetFromMap(IdentityHashMap())
        val stack = ArrayDeque<COSBase>()
        for (i in 0 until fields.size()) fields.getObject(i)?.let { stack.addLast(it) }
        var visited = 0
        while (stack.isNotEmpty() && visited++ < 500_000) {
            val field = (stack.removeLast().let { if (it is COSObject) it.getObject() else it }) as? COSDictionary ?: continue
            if (!seen.add(field)) continue
            val value = field.getDictionaryObject(COSName.V)
            if (value is COSDictionary && (value.containsKey(COSName.BYTERANGE) || value.getCOSName(COSName.TYPE) == COSName.SIG)) {
                return true
            }
            field.getCOSArray(COSName.KIDS)?.let { kids -> for (i in 0 until kids.size()) kids.getObject(i)?.let { stack.addLast(it) } }
        }
        return false
    }

    /** The PDF/A part number declared in the XMP metadata, if any. */
    private fun pdfaPart(root: COSDictionary): Int? {
        val metadata = root.getCOSStream(COSName.METADATA) ?: return null
        return try {
            val bytes = metadata.createInputStream().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (out.size() < 4 shl 20) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
            val xmp = String(bytes, Charsets.UTF_8)
            PDFA_PART.find(xmp)?.groupValues?.get(1)?.toIntOrNull()
        } catch (e: IOException) {
            null
        }
    }

    private class ProgressTracker(private val listener: ProgressListener?) {
        private var last = -1.0
        private var lastStage: Stage? = null

        fun at(stage: Stage, withinStage: Double) {
            val (start, end) = RANGES.getValue(stage)
            // Never move backwards (the duplicate merge runs twice).
            val overall = maxOf(last, start + (end - start) * withinStage.coerceIn(0.0, 1.0))
            if (stage == lastStage && overall - last < 0.002 && withinStage < 1.0) return
            last = overall
            lastStage = stage
            listener?.onProgress(stage, overall)
        }

        companion object {
            val RANGES = mapOf(
                Stage.READING to (0.0 to 0.02),
                Stage.CLEANING to (0.02 to 0.04),
                Stage.DEDUPLICATING to (0.04 to 0.07),
                Stage.OPTIMIZING to (0.07 to 0.80),
                Stage.WRITING to (0.80 to 0.97),
                Stage.VERIFYING to (0.97 to 1.0),
            )
        }
    }

    companion object {
        private val PDFA_PART = Regex("""pdfaid:part\s*(?:=\s*["']\s*|>\s*)(\d)""")
    }
}
