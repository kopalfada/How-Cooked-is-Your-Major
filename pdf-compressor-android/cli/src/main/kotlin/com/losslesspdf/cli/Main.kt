package com.losslesspdf.cli

import com.losslesspdf.engine.CompressionOptions
import com.losslesspdf.engine.PdfCompressionException
import com.losslesspdf.engine.PdfCompressor
import java.io.File
import java.nio.file.Files
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.system.exitProcess

// PDFBox logs a SEVERE stack trace when the JVM will not let it unmap memory-mapped buffers.
// That is harmless (it falls back to the garbage collector), so keep it off the console.
// The reference is held here because java.util.logging only keeps loggers weakly.
private val quietLoggers = listOf("org.apache.pdfbox.io.IOUtils").map { Logger.getLogger(it).apply { level = Level.OFF } }

/** Desktop front end for the engine, used for testing: `pdfcompress in.pdf out.pdf [options]`. */
fun main(args: Array<String>) {
    check(quietLoggers.isNotEmpty())
    val positional = ArrayList<String>()
    var options = CompressionOptions()
    var quiet = false
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--no-jpeg" -> options = options.copy(optimizeJpegs = false)
            "--keep-thumbnails" -> options = options.copy(removeThumbnails = false)
            "--strip-app-data" -> options = options.copy(removePrivateAppData = true)
            "--strip-metadata" -> options = options.copy(removeMetadata = true)
            "--allow-signed" -> options = options.copy(allowSigned = true)
            "--no-objstm" -> options = options.copy(useObjectStreams = false)
            "--threads" -> options = options.copy(threads = args[++i].toInt())
            "--quiet" -> quiet = true
            else -> if (a.startsWith("--")) usage("Unknown option $a") else positional += a
        }
        i++
    }
    if (positional.size != 2) usage(null)
    val input = File(positional[0])
    val output = File(positional[1])
    val work = Files.createTempDirectory("pdfcompress").toFile()
    try {
        var lastPrinted = -1
        val report = PdfCompressor(options).compress(input, output, work, progress = { stage, fraction ->
            val pct = (fraction * 100).toInt()
            if (!quiet && pct != lastPrinted) {
                lastPrinted = pct
                System.err.print("\r%3d%%  %-28s".format(pct, stage.label))
            }
        })
        if (!quiet) System.err.println()
        println(
            "original=${report.originalSize} compressed=${report.compressedSize} " +
                "saved=%.2f%% pages=${report.pageCount} streams=${report.streamsRecompressed} ".format(report.savedFraction * 100) +
                "predicted=${report.imagesPredicted} jpegs=${report.jpegsOptimized} dups=${report.duplicatesMerged} " +
                "thumbs=${report.thumbnailsRemoved} objstm=${report.usedObjectStreams} ms=${report.elapsedMillis}",
        )
        report.notes.forEach { println("note: $it") }
    } catch (e: PdfCompressionException) {
        System.err.println("\nerror (${e.reason}): ${e.message}")
        exitProcess(2)
    } finally {
        work.deleteRecursively()
    }
}

private fun usage(error: String?): Nothing {
    error?.let { System.err.println(it) }
    System.err.println(
        "usage: pdfcompress <input.pdf> <output.pdf> [--no-jpeg] [--keep-thumbnails] [--strip-app-data] " +
            "[--strip-metadata] [--allow-signed] [--no-objstm] [--threads N] [--quiet]",
    )
    exitProcess(64)
}
