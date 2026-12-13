package com.losslesspdf.compressor

import android.content.Context
import java.io.File

/** The app's scratch folders, all inside the cache directory. */
class Storage(context: Context) {
    val root: File = context.cacheDir
    /** Temporary files of the engine while it works. */
    val work = File(root, "work")
    /** Copy of the input, only for sources that cannot be read in place (e.g. streamed from the cloud). */
    val input = File(root, "input")
    /** The finished file, shared with other apps through the FileProvider. */
    val output = File(root, "output")

    fun clearAll() {
        work.deleteRecursively()
        input.deleteRecursively()
        output.deleteRecursively()
    }

    fun clearTemporary() {
        work.deleteRecursively()
        input.deleteRecursively()
    }

    fun freeBytes(): Long = root.usableSpace
}
