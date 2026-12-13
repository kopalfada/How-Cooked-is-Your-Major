package com.losslesspdf.engine

import org.apache.pdfbox.cos.COSName
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertNull

/** The PDFBox classes that cannot load on Android must come from this module's patched copies. */
class AndroidSafetyTest {
    @Test
    fun patchedPdfboxClassesReplaceTheOriginals() {
        // Only exists in the patched FilterFactory.
        Class.forName("org.apache.pdfbox.filter.FilterFactory\$UnavailableFilter")
        val pdfboxJar = File(COSName::class.java.protectionDomain.codeSource.location.toURI())
        ZipFile(pdfboxJar).use { zip ->
            assertNull(zip.getEntry("org/apache/pdfbox/filter/FilterFactory.class"), "original FilterFactory in $pdfboxJar")
            assertNull(zip.getEntry("org/apache/pdfbox/pdmodel/PDDocument.class"), "original PDDocument in $pdfboxJar")
        }
    }
}
