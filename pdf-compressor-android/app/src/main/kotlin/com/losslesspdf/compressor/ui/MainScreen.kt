package com.losslesspdf.compressor.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.losslesspdf.compressor.BuildConfig
import com.losslesspdf.compressor.JobManager
import com.losslesspdf.compressor.JobState
import com.losslesspdf.compressor.PickedPdf
import com.losslesspdf.compressor.Settings
import com.losslesspdf.compressor.formatDuration
import com.losslesspdf.compressor.formatPercent
import com.losslesspdf.compressor.formatSize
import com.losslesspdf.engine.CompressionReport
import com.losslesspdf.engine.PdfCompressionException
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen() {
    val context = LocalContext.current
    val state by JobManager.state.collectAsStateWithLifecycle()
    val settings by JobManager.settings.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showAbout by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        JobManager.messages.collect { snackbar.showSnackbar(it) }
    }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) JobManager.pick(uri)
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) JobManager.saveTo(uri)
    }
    // Asked for once, so progress and results can be shown while the app is in the background.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    fun pick() = pickLauncher.launch(arrayOf("application/pdf"))

    fun compress(allowSigned: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        JobManager.start(allowSigned)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("PDF Compressor") },
                actions = {
                    IconButton(onClick = { showAbout = true }) {
                        Icon(Icons.Filled.Info, contentDescription = "About")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Intro()
            val job = state.job
            val running = job is JobState.Running
            FileCard(picked = state.picked, enabled = !running, onPick = ::pick)

            when (job) {
                is JobState.Idle, is JobState.Cancelled -> state.picked?.let {
                    OptionsCard(settings, onChange = JobManager::updateSettings)
                    if (job is JobState.Cancelled) {
                        Text("Cancelled. Your original file was not changed.", style = MaterialTheme.typography.bodyMedium)
                    }
                    Button(onClick = { compress() }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                        Text("Compress", style = MaterialTheme.typography.titleMedium)
                    }
                }
                is JobState.Running -> ProgressCard(job, onCancel = JobManager::cancel)
                is JobState.Finished -> ResultCard(
                    report = job.report,
                    output = job.output,
                    saving = state.saving,
                    onSave = { job.output?.let { saveLauncher.launch(it.name) } },
                    onShare = { job.output?.let { share(context, it) } },
                    onOpen = { job.output?.let { open(context, it) } },
                    onAnother = ::pick,
                )
                is JobState.Failed -> ErrorCard(
                    failure = job,
                    onCompressAnyway = { compress(allowSigned = true) },
                    onBack = JobManager::reset,
                    onPick = ::pick,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            confirmButton = { TextButton(onClick = { showAbout = false }) { Text("OK") } },
            title = { Text("About") },
            text = {
                Text(
                    "PDF Compressor ${BuildConfig.VERSION_NAME}\n\n" +
                        "Compression here is lossless: text, vector graphics, fonts and every image pixel stay exactly " +
                        "the same. The app only finds a more efficient way to store them: better Deflate and JPEG " +
                        "entropy coding, image row prediction, merging duplicate images and fonts, compact object " +
                        "streams, and dropping unused objects and embedded thumbnails.\n\n" +
                        "Your files never leave the device.\n\n" +
                        "Built with Apache PDFBox, licensed under the Apache License 2.0.",
                )
            },
        )
    }
}

@Composable
private fun Intro() {
    Column {
        Text("Smaller PDFs, same quality", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "Every page, image and font stays bit-for-bit identical. Only the way the data is stored gets " +
                "more efficient. Handles files of 500 MB and more, entirely on your device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FileCard(picked: PickedPdf?, enabled: Boolean, onPick: () -> Unit) {
    OutlinedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            PdfBadge()
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    picked?.name ?: "No PDF selected",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    picked?.let { formatSize(it.size) } ?: "Choose a file to get started",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (picked != null) {
                TextButton(onClick = onPick, enabled = enabled) { Text("Change") }
            }
        }
        if (picked == null) {
            Button(onClick = onPick, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Text("Choose PDF")
            }
        } else if (JobManager.isLarge(picked)) {
            Notice(
                icon = Icons.Filled.Warning,
                text = "This file is larger than 500 MB. It will work, but takes longer and needs about " +
                    "${formatSize(picked.size * 2)} of free storage while it runs.",
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            )
        }
    }
}

@Composable
private fun PdfBadge() {
    Box(
        modifier = Modifier
            .size(48.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "PDF",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

@Composable
private fun Notice(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun OptionsCard(settings: Settings, onChange: (Settings) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Options", style = MaterialTheme.typography.titleMedium)
                Text(
                    "All options are lossless",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "Hide options" else "Show options",
            )
        }
        if (expanded) {
            HorizontalDivider()
            OptionRow(
                title = "Optimize JPEG images",
                description = "Re-packs JPEG data with optimal coding tables. The pixels stay identical.",
                checked = settings.optimizeJpegs,
                onChange = { onChange(settings.copy(optimizeJpegs = it)) },
            )
            OptionRow(
                title = "Remove page thumbnails",
                description = "Small preview images embedded by old software. Viewers draw their own.",
                checked = settings.removeThumbnails,
                onChange = { onChange(settings.copy(removeThumbnails = it)) },
            )
            OptionRow(
                title = "Remove editing data",
                description = "Private data some editors (e.g. Illustrator) store for re-editing. It never affects how the PDF looks.",
                checked = settings.removePrivateAppData,
                onChange = { onChange(settings.copy(removePrivateAppData = it)) },
            )
            OptionRow(
                title = "Remove metadata",
                description = "Title, author and XMP metadata. Always kept for PDF/A archive files.",
                checked = settings.removeMetadata,
                onChange = { onChange(settings.copy(removeMetadata = it)) },
            )
        }
    }
}

@Composable
private fun OptionRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun ProgressCard(job: JobState.Running, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp)) {
            Text(
                when {
                    job.cancelling -> "Cancelling…"
                    job.note != null -> job.note
                    else -> job.stage?.label ?: "Starting…"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(14.dp))
            if (job.stage == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { job.fraction }, modifier = Modifier.fillMaxWidth())
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${(job.fraction * 100).toInt()}%", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onCancel, enabled = !job.cancelling) { Text("Cancel") }
            }
            Text(
                "You can switch to other apps. Compression keeps running in the background.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ResultCard(
    report: CompressionReport,
    output: File?,
    saving: Boolean,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onOpen: () -> Unit,
    onAnother: () -> Unit,
) {
    val colors = if (output != null) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(Modifier.fillMaxWidth(), colors = colors) {
        Column(Modifier.padding(20.dp)) {
            if (output != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.tertiary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${formatPercent(report.savedFraction)} smaller",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "${formatSize(report.originalSize)} → ${formatSize(report.compressedSize)}",
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Text("Already fully compressed", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "No lossless saving was found: this PDF is already stored efficiently. Making it smaller " +
                        "would mean lowering image quality, which this app never does. Your original is unchanged.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(12.dp))
            Details(report, verified = output != null)
            if (output != null) {
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = onSave, enabled = !saving) { Text(if (saving) "Saving…" else "Save") }
                    OutlinedButton(onClick = onShare) {
                        Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share")
                    }
                    TextButton(onClick = onOpen) { Text("Open") }
                }
            }
            TextButton(onClick = onAnother, modifier = Modifier.padding(top = 4.dp)) { Text("Compress another PDF") }
        }
    }
}

@Composable
private fun Details(report: CompressionReport, verified: Boolean) {
    fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
    val lines = buildList {
        add(count(report.pageCount, "page", "pages") + if (verified) ", structure verified" else "")
        if (report.jpegsOptimized > 0) {
            add(count(report.jpegsOptimized, "JPEG image", "JPEG images") + " repacked losslessly")
        }
        if (report.imagesPredicted > 0) {
            add(count(report.imagesPredicted, "image", "images") + " re-encoded with PNG prediction")
        }
        if (report.duplicatesMerged > 0) {
            add(count(report.duplicatesMerged, "duplicate object", "duplicate objects") + " merged (images, fonts and the like)")
        }
        if (report.streamsRecompressed > 0) {
            add(count(report.streamsRecompressed, "data stream", "data streams") + " re-compressed")
        }
        if (report.thumbnailsRemoved > 0) {
            add(count(report.thumbnailsRemoved, "embedded thumbnail", "embedded thumbnails") + " removed")
        }
        addAll(report.notes)
        add("Finished in ${formatDuration(report.elapsedMillis)}")
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        lines.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun ErrorCard(failure: JobState.Failed, onCompressAnyway: () -> Unit, onBack: () -> Unit, onPick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(20.dp)) {
            Text(
                when (failure.reason) {
                    PdfCompressionException.Reason.ENCRYPTED -> "Password-protected PDF"
                    PdfCompressionException.Reason.SIGNED -> "Digitally signed PDF"
                    PdfCompressionException.Reason.NOT_A_PDF -> "Not a PDF"
                    PdfCompressionException.Reason.DAMAGED -> "Damaged PDF"
                    else -> "Could not compress this file"
                },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.height(6.dp))
            Text(failure.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            if (failure.reason == PdfCompressionException.Reason.SIGNED) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "You can compress it anyway. The content stays identical, but the signature will no longer be valid.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (failure.reason == PdfCompressionException.Reason.SIGNED) {
                    Button(onClick = onCompressAnyway) { Text("Compress anyway") }
                } else if (failure.reason == null) {
                    Button(onClick = onBack) { Text("Try again") }
                }
                OutlinedButton(onClick = onPick) { Text("Choose another") }
            }
        }
    }
}

private fun contentUri(context: Context, file: File) =
    FileProvider.getUriForFile(context, "${context.packageName}.files", file)

private fun share(context: Context, file: File) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("application/pdf")
        .putExtra(Intent.EXTRA_STREAM, contentUri(context, file))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share compressed PDF"))
}

private fun open(context: Context, file: File) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(contentUri(context, file), "application/pdf")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent.createChooser(intent, "Open with"))
    }
}
