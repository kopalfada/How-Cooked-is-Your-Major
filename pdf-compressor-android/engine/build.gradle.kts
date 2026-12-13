import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
}

val pdfboxVersion = "3.0.8"

// The stock PDFBox jar. It is only used as input for the repackaging task below.
val pdfboxOriginal: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    pdfboxOriginal("org.apache.pdfbox:pdfbox:$pdfboxVersion")
}

// Two PDFBox classes cannot load on Android, which has no java.awt / javax.imageio:
//  - PDDocument has a static initializer that touches AWT colour classes;
//  - FilterFactory eagerly constructs the image codecs, which link against javax.imageio.
// This jar is PDFBox minus those two classes; patched copies in src/main/java replace them.
// (Checked on the JVM by running the CLI with --limit-modules java.base,java.logging.)
val replacedPdfboxClasses = listOf(
    "org/apache/pdfbox/pdmodel/PDDocument.class",
    "org/apache/pdfbox/filter/FilterFactory.class",
)

val androidSafePdfbox = tasks.register<Jar>("androidSafePdfboxJar") {
    description = "Repackages PDFBox without the classes that have Android-safe copies in this module."
    archiveFileName.set("pdfbox-$pdfboxVersion-android-safe.jar")
    destinationDirectory.set(layout.buildDirectory.dir("pdfbox"))
    // Excludes inside a child copy spec are not part of the task's up-to-date check, so
    // declare them explicitly; otherwise editing the list can leave a stale jar behind.
    inputs.property("replacedClasses", replacedPdfboxClasses)
    from({ pdfboxOriginal.map { zipTree(it) } }) {
        exclude(replacedPdfboxClasses)
        exclude("META-INF/MANIFEST.MF")
    }
    doLast {
        val jar = archiveFile.get().asFile
        val leftovers = zipTree(jar).matching { include(replacedPdfboxClasses) }.files
        check(leftovers.isEmpty()) { "Replaced PDFBox classes are still in $jar" }
    }
}

dependencies {
    api(files(androidSafePdfbox))
    api("org.apache.pdfbox:pdfbox-io:$pdfboxVersion")
    api("org.apache.pdfbox:fontbox:$pdfboxVersion")
    implementation("commons-logging:commons-logging:1.3.5")

    testImplementation(kotlin("test"))
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        // Compile against the Java 17 API only, so nothing newer than Android supports sneaks in.
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
}
