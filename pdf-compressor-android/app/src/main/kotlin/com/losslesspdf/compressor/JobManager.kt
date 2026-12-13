package com.losslesspdf.compressor

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import com.losslesspdf.engine.ChannelRandomAccessRead
import com.losslesspdf.engine.CompressionCancelledException
import com.losslesspdf.engine.CompressionOptions
import com.losslesspdf.engine.CompressionReport
import com.losslesspdf.engine.PdfCompressionException
import com.losslesspdf.engine.PdfCompressor
import com.losslesspdf.engine.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.apache.pdfbox.io.RandomAccessRead
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

data class PickedPdf(val uri: Uri, val name: String, val size: Long)

data class Settings(
    val optimizeJpegs: Boolean = true,
    val removeThumbnails: Boolean = true,
    val removePrivateAppData: Boolean = false,
    val removeMetadata: Boolean = false,
)

sealed interface JobState {
    data object Idle : JobState

    data class Running(
        val stage: Stage?,
        val fraction: Float,
        val note: String? = null,
        val cancelling: Boolean = false,
    ) : JobState

    /** [output] is null when no lossless saving was possible. */
    data class Finished(val report: CompressionReport, val output: File?) : JobState

    data class Failed(val message: String, val reason: PdfCompressionException.Reason? = null) : JobState

    data object Cancelled : JobState
}

data class UiState(
    val picked: PickedPdf? = null,
    val job: JobState = JobState.Idle,
    val saving: Boolean = false,
)

private class NotEnoughSpaceException(message: String) : IOException(message)

/**
 * Owns the one compression job the app runs at a time. Lives as long as the process, so the
 * UI can be closed and reopened while a job runs; [CompressionService] keeps the process in
 * the foreground meanwhile.
 */
object JobManager {
    private const val TAG = "JobManager"
    private const val LARGE_FILE_BYTES = 500L * 1000 * 1000

    private lateinit var app: Context
    private lateinit var storage: Storage

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-off messages for a snackbar. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cancelled = AtomicBoolean(false)

    fun init(context: Context) {
        app = context.applicationContext
        storage = Storage(app)
        val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _settings.value = Settings(
            optimizeJpegs = prefs.getBoolean("optimizeJpegs", true),
            removeThumbnails = prefs.getBoolean("removeThumbnails", true),
            removePrivateAppData = prefs.getBoolean("removePrivateAppData", false),
            removeMetadata = prefs.getBoolean("removeMetadata", false),
        )
    }

    fun isLarge(picked: PickedPdf): Boolean = picked.size > LARGE_FILE_BYTES

    fun updateSettings(settings: Settings) {
        _settings.value = settings
        app.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putBoolean("optimizeJpegs", settings.optimizeJpegs)
            .putBoolean("removeThumbnails", settings.removeThumbnails)
            .putBoolean("removePrivateAppData", settings.removePrivateAppData)
            .putBoolean("removeMetadata", settings.removeMetadata)
            .apply()
    }

    /** Selects a PDF (from the picker or a share). */
    fun pick(uri: Uri) {
        if (_state.value.job is JobState.Running) {
            message("Wait for the current file to finish, or cancel it first.")
            return
        }
        scope.launch {
            val picked = describe(uri)
            if (picked == null) {
                message("That file could not be opened.")
                return@launch
            }
            storage.output.deleteRecursively()
            _state.value = UiState(picked = picked)
        }
    }

    /** Back to the start screen with the same file selected. */
    fun reset() {
        if (_state.value.job is JobState.Running) return
        storage.output.deleteRecursively()
        _state.update { it.copy(job = JobState.Idle, saving = false) }
    }

    fun start(allowSigned: Boolean = false) {
        val current = _state.value
        val picked = current.picked ?: return
        if (current.job is JobState.Running) return
        cancelled.set(false)
        _state.value = current.copy(job = JobState.Running(stage = null, fraction = 0f), saving = false)
        CompressionService.start(app)
        val options = _settings.value.let {
            CompressionOptions(
                optimizeJpegs = it.optimizeJpegs,
                removeThumbnails = it.removeThumbnails,
                removePrivateAppData = it.removePrivateAppData,
                removeMetadata = it.removeMetadata,
                allowSigned = allowSigned,
            )
        }
        Thread({ run(picked, options) }, "pdf-compress").start()
    }

    fun cancel() {
        cancelled.set(true)
        _state.update { s ->
            val job = s.job
            if (job is JobState.Running) s.copy(job = job.copy(cancelling = true)) else s
        }
    }

    /** Copies the finished file to a location the user chose with the system "save" dialog. */
    fun saveTo(uri: Uri) {
        val output = (_state.value.job as? JobState.Finished)?.output ?: return
        _state.update { it.copy(saving = true) }
        scope.launch {
            val result = try {
                openOutput(uri).use { out -> output.inputStream().use { it.copyTo(out, 1 shl 20) } }
                "Saved ${output.name}"
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                "Could not save the file: ${e.message ?: e.javaClass.simpleName}"
            }
            _state.update { it.copy(saving = false) }
            message(result)
        }
    }

    private fun openOutput(uri: Uri): OutputStream {
        val resolver = app.contentResolver
        // "wt" truncates an existing file; some providers only understand "w".
        return try {
            resolver.openOutputStream(uri, "wt")
        } catch (e: Exception) {
            null
        } ?: resolver.openOutputStream(uri, "w") ?: throw IOException("The destination could not be opened")
    }

    private fun message(text: String) {
        _messages.tryEmit(text)
    }

    private fun describe(uri: Uri): PickedPdf? {
        val resolver = app.contentResolver
        var name: String? = null
        var size = -1L
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                    val s = c.getColumnIndex(OpenableColumns.SIZE)
                    if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "query failed for $uri", e)
        }
        try {
            resolver.openFileDescriptor(uri, "r")?.use { if (size < 0) size = it.statSize } ?: return null
        } catch (e: Exception) {
            Log.w(TAG, "cannot open $uri", e)
            return null
        }
        val fallbackName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "document.pdf"
        return PickedPdf(uri, name ?: fallbackName, size)
    }

    private fun run(picked: PickedPdf, options: CompressionOptions) {
        storage.clearAll()
        val result: JobState = try {
            // The engine keeps replaced streams in a scratch file and writes the result next
            // to it, so budget twice the input size (plus some slack).
            if (picked.size > 0) requireSpace(picked.size * 2 + (64L shl 20))
            val source = openSource(picked)
            storage.output.mkdirs()
            val output = File(storage.output, compressedName(picked.name))
            var lastPermille = -1
            var lastStage: Stage? = null
            val report = PdfCompressor(options).compress(
                source = source,
                output = output,
                workDir = storage.work,
                progress = { stage, fraction ->
                    val permille = (fraction * 1000).toInt()
                    if (permille != lastPermille || stage != lastStage) {
                        lastPermille = permille
                        lastStage = stage
                        updateRunning { it.copy(stage = stage, fraction = fraction.toFloat(), note = null) }
                    }
                },
                cancel = { cancelled.get() },
            )
            if (report.isSmaller) {
                JobState.Finished(report, output)
            } else {
                output.delete()
                JobState.Finished(report, null)
            }
        } catch (e: CompressionCancelledException) {
            JobState.Cancelled
        } catch (e: PdfCompressionException) {
            JobState.Failed(e.message ?: "This PDF cannot be compressed.", e.reason)
        } catch (e: NotEnoughSpaceException) {
            JobState.Failed(e.message ?: "Not enough free storage.")
        } catch (e: IOException) {
            Log.w(TAG, "I/O error", e)
            if (cancelled.get()) JobState.Cancelled else JobState.Failed("Could not read or write the file (${e.message}).")
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "out of memory", e)
            JobState.Failed("The device ran out of memory while processing this file.")
        } catch (e: Throwable) {
            Log.e(TAG, "compression failed", e)
            JobState.Failed("Unexpected error: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            storage.clearTemporary()
        }
        if (result !is JobState.Finished || result.output == null) storage.output.deleteRecursively()
        _state.update { it.copy(job = result) }
    }

    private fun updateRunning(change: (JobState.Running) -> JobState.Running) {
        _state.update { s ->
            val job = s.job
            if (job is JobState.Running) s.copy(job = change(job).copy(cancelling = job.cancelling)) else s
        }
    }

    private fun requireSpace(bytes: Long) {
        val free = storage.freeBytes()
        if (free < bytes) {
            throw NotEnoughSpaceException(
                "Not enough free storage: this file needs about ${formatSize(bytes)}, " +
                    "but only ${formatSize(free)} is free.",
            )
        }
    }

    /**
     * Reads the document in place through its file descriptor when the provider hands out a
     * real file (the usual case), so even a 500 MB PDF is never copied or loaded into memory.
     * Streams that cannot seek (some cloud providers) are copied to the cache first.
     */
    private fun openSource(picked: PickedPdf): RandomAccessRead {
        val resolver = app.contentResolver
        val pfd = resolver.openFileDescriptor(picked.uri, "r") ?: throw IOException("The file could not be opened")
        if (pfd.statSize >= 0) {
            val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd) // closes pfd with it
            val channel = stream.channel
            try {
                channel.read(ByteBuffer.allocate(1), 0) // positional reads must work
                return ChannelRandomAccessRead(channel)
            } catch (e: IOException) {
                Log.i(TAG, "descriptor is not seekable, copying instead", e)
                channel.close()
            }
        } else {
            pfd.close()
        }
        updateRunning { it.copy(note = "Copying the file to app storage…") }
        if (picked.size > 0) requireSpace(picked.size * 3 + (64L shl 20))
        storage.input.mkdirs()
        val copy = File(storage.input, "source.pdf")
        (resolver.openInputStream(picked.uri) ?: throw IOException("The file could not be opened")).use { input ->
            FileOutputStream(copy).use { out -> copyCancellable(input, out) }
        }
        return ChannelRandomAccessRead.open(copy)
    }

    private fun copyCancellable(input: InputStream, out: OutputStream) {
        val buffer = ByteArray(1 shl 20)
        while (true) {
            if (cancelled.get()) throw CompressionCancelledException()
            val n = input.read(buffer)
            if (n < 0) return
            out.write(buffer, 0, n)
        }
    }
}
