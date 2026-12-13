# PDF Compressor (Android)

An Android app that makes PDF files smaller **without losing any quality**. Every page,
font, vector drawing and image pixel in the output is identical to the input. The app only
stores the same data more efficiently. It works fully offline and handles files of 500 MB
and more.

## What it does to a PDF

All of these steps are lossless:

| Step | Effect |
| --- | --- |
| Re-compress streams with Deflate level 9 | Smaller text, vector and font data |
| Turn LZW, ASCII85, ASCIIHex and RunLength streams into Deflate | Removes old, wasteful encodings |
| PNG row prediction for raw images | Typically 2–10× smaller for charts, screenshots and scans stored uncompressed |
| JPEG Huffman optimisation (like `jpegtran -optimize`), restart-marker and metadata removal | Usually 3–10% off each JPEG; the decoded pixels are bit-identical |
| Merge duplicate images, fonts, ICC profiles and graphics states | Big gains in documents that repeat a logo or font per page |
| Pack small objects into object streams with a compressed cross-reference stream | Smaller file structure |
| Drop unreachable objects and embedded page thumbnails | Removes dead weight |
| Optional: remove editor private data (`/PieceInfo`) and metadata | Off by default; metadata is always kept for PDF/A |

A new encoding is only kept when it is smaller than the original. After writing, the app
reopens the output and checks its structure: page count and every stream. If anything is
wrong, the output is discarded.

The app does **not** downsample or re-encode images at lower quality. That means it cannot
work miracles: a PDF that is mostly well-compressed photos usually gets 3–8% smaller. Files
from office suites, scanners that store raw images, or documents with repeated images
typically gain 10–60%.

### Measured on test files

| File | Saved |
| --- | --- |
| LibreOffice report (text, charts, photos) | 13.1% |
| ReportLab document (10 pages) | 8.4% |
| Ghostscript-written report | 3.8% |
| ImageMagick-written image PDF | 9.0% |
| Uncompressed PDF | 90.2% |
| Synthetic stress file (all filter types, duplicates, thumbnails) | 60.0% |
| Synthetic 502 MB file: 257 pages of 300-dpi images, a fifth of them repeats | 29.2% (502 → 356 MB) |

Each output was checked with `tools/verify-lossless.sh`: qpdf structure check, identical
extracted text, identical decoded images, and identical renders in both poppler and MuPDF.

## Large files

- The input is read in place through its file descriptor, never loaded into memory.
  If a provider only offers a stream, it is copied to the cache first.
- Streams are processed in parallel, with memory buffers sized to the device's heap.
  Anything larger spills to temporary files.
- The 502 MB test file compresses in about 10 s on a desktop JVM limited to a 256 MB heap,
  and runs within a 96 MB heap.
- On a phone, compression runs in a foreground service with a progress notification, so it
  continues while you use other apps.
- About twice the file's size must be free in storage while a job runs.

## Files the app refuses

- **Encrypted PDFs.** They are left alone.
- **Digitally signed PDFs.** Rewriting would invalidate the signature, so the app asks first.
- **Damaged files and non-PDF files.**

## Building

Requirements: JDK 17 or newer and the Android SDK (platform 36). Set `sdk.dir` in
`local.properties` or set `ANDROID_HOME`.

```sh
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :engine:test              # engine unit tests (JVM)
./gradlew :app:connectedDebugAndroidTest   # on-device tests (needs a device or emulator)
```

### Signed release build

Create a keystore once, and keep it safe: updates must be signed with the same key.

```sh
keytool -genkeypair -v -keystore release.jks -alias pdfcompressor -keyalg RSA -keysize 4096 -validity 10000
```

Then create `keystore.properties` in this folder. Both files are gitignored.

```properties
storeFile=release.jks
storePassword=...
keyAlias=pdfcompressor
keyPassword=...
```

Run `./gradlew :app:assembleRelease`. The APK is
`app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties`, the release
build is signed with the debug key.

### Desktop command line

The same engine has a small command-line front end, useful for testing on a computer:

```sh
./gradlew :cli:installDist
cli/build/install/pdfcompress/bin/pdfcompress input.pdf output.pdf
```

## Project layout

| Path | Contents |
| --- | --- |
| `engine/` | The compressor: a plain JVM library built on Apache PDFBox 3 |
| `app/` | The Android app: Jetpack Compose UI, foreground service, on-device tests |
| `cli/` | The desktop command-line front end |
| `tools/` | Test-file generators and `verify-lossless.sh` (needs qpdf, poppler-utils and mupdf-tools) |

### PDFBox on Android

Desktop PDFBox expects `java.awt` and `javax.imageio`, and Android has neither. Two PDFBox
classes would fail to load because of this:

- `PDDocument`, because of its static AWT warm-up;
- `FilterFactory`, because it eagerly builds the image codecs.

`engine/src/main/java` holds patched copies of both classes. `engine/build.gradle.kts`
repackages the PDFBox jar without the originals. The engine never decodes image codecs
through PDFBox: it uses its own decoders for Deflate, LZW, ASCII85, ASCIIHex and
RunLength, and handles JPEG data at the entropy-coding level.

## License

The app's code is provided as-is. Apache PDFBox and FontBox are licensed under the Apache
License 2.0. The patched PDFBox files keep their original license headers.
