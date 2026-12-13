package com.losslesspdf.compressor

import java.util.Locale

/** Human-readable size, using the same 1000-based units Android shows in its file pickers. */
fun formatSize(bytes: Long): String {
    if (bytes < 0) return "unknown size"
    if (bytes < 1000) return "$bytes B"
    val units = arrayOf("kB", "MB", "GB", "TB")
    var value = bytes / 1000.0
    var unit = 0
    while (value >= 1000 && unit < units.size - 1) {
        value /= 1000
        unit++
    }
    val pattern = if (value >= 100) "%.0f %s" else "%.1f %s"
    return String.format(Locale.getDefault(), pattern, value, units[unit])
}

fun formatPercent(fraction: Double): String =
    String.format(Locale.getDefault(), if (fraction >= 0.1) "%.0f%%" else "%.1f%%", fraction * 100)

fun formatDuration(millis: Long): String {
    val seconds = (millis + 500) / 1000
    return when {
        seconds < 1 -> "under a second"
        seconds < 60 -> "$seconds s"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }
}

/** "report.pdf" -> "report-compressed.pdf" */
fun compressedName(original: String): String {
    val clean = original.replace('/', '_').replace('\\', '_').trim().ifEmpty { "document.pdf" }
    val base = if (clean.endsWith(".pdf", ignoreCase = true)) clean.dropLast(4) else clean
    return "$base-compressed.pdf"
}
