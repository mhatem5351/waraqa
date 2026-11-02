# Waraqa architecture

Waraqa (ورقة, "sheet of paper") is an offline, ad-free document scanner for Android. It is built first for a Samsung S24 Ultra.

## Product rules

- No network permission, ads, accounts, telemetry or watermarks. `INTERNET` is stripped in the manifest.
- Every feature works offline. All data stays on the phone unless the user shares it.
- arm64-v8a only. Target: release APK under 45 MB including models.
- Fast path: open app, scan, share PDF in as few taps as possible.
- English and Arabic UI with full RTL support. Light and dark themes.

## v1 scope

Live overlay with smoothed edges; optional auto-capture with a stability and duplicate guard; batch capture with thumbnail strip; quick edit of the last page; crop with magnifier; automatic filter plus Colour, Grey and B&W; reorder, rotate, delete, retake; gallery import; multi-page PDF export; offline Arabic and English OCR with a searchable PDF; library search on OCR text.

Out of scope: cloud sync, accounts, ID-card and QR modes, AI chat, collaboration, bundled full OpenCV.

## Modules

Dependencies only point downwards in this list.

| Module | Type | Owns |
|---|---|---|
| `:app` | Android app | Activity, navigation, library, review, crop, export screens |
| `:capture` | Android lib | CameraX, live overlay, auto-capture, capture screen |
| `:data` | Android lib | Document store, on-disk layout, processing and export orchestration |
| `:ocr` | Android lib | On-device OCR behind `OcrEngine` |
| `:detect` | Android lib | LiteRT segmentation model, mask to quad, smoothing, stability |
| `:imaging` | Android lib + NDK | C++ warp, filters and quad fitting, exposed through Kotlin |
| `:pdf` | Kotlin JVM | Hand-written PDF writer with direct JPEG, CCITT G4 and invisible text layer |
| `:designsystem` | Android lib | Theme tokens, shared components, icons |
| `:core` | Kotlin JVM | Shared pure types and interfaces in `app.waraqa.core` |

`core` is the contract between modules. Change it only by coordinating with its consumers.

## Key decisions

- **No OpenCV.** Warp, enhancement and quad fitting are a small C++ library, which saves about 15 MB.
- **No Room or KSP.** Each document is a directory with an atomically replaced `manifest.json`, read with the platform's `org.json`. No KSP release matches current Kotlin, and this is lighter.
- **No image-loading library.** A small `LruCache` thumbnail loader is enough.
- **No `material-icons-extended`.** Icons are individual vector drawables.
- **Hand-written PDF writer.** JPEG bytes go in unchanged as `/DCTDecode`, so saving never re-encodes. B&W pages use CCITT G4. The text layer uses the same glyphless-font technique as Tesseract and OCRmyPDF.
- **Non-destructive editing.** The original capture is kept. Crop, rotation and filter are stored in the manifest and rendered on demand, so any edit can be redone at full quality.

## On-disk layout

```
files/documents/<documentId>/
  manifest.json          title, timestamps, ordered pages with quad, rotation, filter
  pages/<pageId>.jpg     original capture, never modified
  render/<pageId>.jpg    processed output, safe to delete and regenerate
  thumb/<pageId>.jpg     thumbnail, safe to delete and regenerate
  ocr/<pageId>.json      words with boxes
                         render/ and ocr/ also hold small sidecar files that track freshness
cache/share/             exported PDFs passed to FileProvider
```

## Performance targets on the S24 Ultra

| Operation | Target |
|---|---|
| Cold start to camera ready | < 700 ms |
| Live detection | >= 10 fps, without blocking preview |
| Capture to thumbnail in strip | < 400 ms |
| Warp and filter a 12 MP page | < 250 ms |
| Export 10 pages to PDF | < 1 s when renders already exist |
