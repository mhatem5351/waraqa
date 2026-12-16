# Waraqa (ورقة)

![Waraqa: a document scanner that turns paper into searchable PDFs, with no ads and no internet access](docs/images/hero.png)

An offline, ad-free document scanner for Android, built as a CamScanner replacement for a Samsung S24 Ultra. Waraqa means "sheet of paper" in Arabic.

No ads, accounts or watermarks. The app has no internet permission, so your documents can't leave the phone unless you share them.

## Features

- Live page outline, with optional auto-capture that waits for a new page before shooting again
- Batch scanning, with volume-key capture and quick edits from the camera
- Crop with a magnifier, rotate, reorder, retake, and add pages
- Automatic, Original, Colour, Grey, and B&W filters that remove shadows
- Offline Arabic and English text recognition, and search across your documents
- PDF export with a hidden searchable text layer, and very small B&W pages
- English and Arabic interfaces with right-to-left layout, in light and dark themes

Edits never change the original photo, so you can always re-crop or change a filter later.

## Build

You need JDK 17 or newer and the Android SDK with `platforms;android-37.0`, `build-tools;37.0.0`, `ndk;28.2.13676358`, and `cmake;3.22.1`.

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
./gradlew :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with the local debug key, which is fine for your own phone. Use a private release key before distributing it. It only targets `arm64-v8a`.

The Gradle wrapper downloads from a mirror because `services.gradle.org` was very slow during setup. The official SHA-256 checksum is pinned in `gradle/wrapper/gradle-wrapper.properties`.

## Known limits

- Two-column pages are read straight across the columns.
- Arabic OCR sometimes misses the space between words, so searching for one of those words can miss it.
- Android apps can only get 12.5 MP stills from this camera, not 50 MP or 200 MP.
- PDF text copy hasn't been tested in Adobe Acrobat.

## Licensing

Waraqa is free software under the [GNU General Public License v3.0](LICENSE). You can use, change and share it, and anything you distribute that is built on it must stay under the same licence.

GPL-3.0 matches the bundled [FairScan](https://github.com/pynicolas/FairScan) segmentation model (`detect/src/main/assets/document_segmentation.tflite`), which is GPL-3.0. That model was trained on the FairScan dataset, whose terms don't allow commercial use, so check them before using Waraqa commercially.

Other bundled components keep their own licences: the PP-OCRv5 models (Apache-2.0) and ONNX Runtime (MIT).

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for the design and [ocr/README.md](ocr/README.md) for rebuilding the OCR runtime.
