# PDF Shelf

PDF Shelf is an offline document reader for Android 8.0 and later. The app interface is in Russian.

## Install

Download the APK from [GitHub Releases](../../releases/latest) and open it on your Android device. If Android asks for permission to install apps from that source, allow it for the app you used to open the APK.

The APK uses a debug signing key for manual installation. Its signature has been verified. The app has yet to be tested on a device.

## Features

- Import multiple documents using the Android file picker or select PDF Shelf in Android's Open with menu.
- Browse first-page thumbnails for PDFs and content excerpts for other supported documents.
- Search the library by filename.
- Turn pages with swipes or buttons, jump to a page, and zoom with pinch or double tap.
- Resume reading from the last viewed page.
- Rename, duplicate, export, share, and delete library files.

## Supported formats

| Format | Built-in viewer |
| --- | --- |
| PDF | Rendered pages |
| DOC, DOCX, ODT | Text and basic document structure |
| XLS, XLSX, ODS | Sheets with cell values |
| PPT, PPTX, ODP | Slide-by-slide content preview |
| TXT, CSV, TSV | UTF-8 text or delimited tables |

Office previews simplify formatting and may omit complex graphics, formulas without stored results, and parts of very large files. Use **Open in another app** from the file menu to view the original in a compatible office app.

Importing creates a copy in the app's private storage. Renaming or deleting a library file affects that copy. Use **Save as** to export a copy to a folder of your choice. The app requires no internet connection or broad storage permissions.

## Build from source

Use Android Studio or JDK 17+, Android SDK Platform 37, and Android SDK Build-Tools 36.0.0. Open the repository in Android Studio or set `ANDROID_HOME` to the SDK location.

On Windows:

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

On macOS or Linux:

```sh
./gradlew :app:assembleDebug :app:lintDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The lint report is at `app/build/reports/lint-results-debug.html`.

PDF Shelf is written in Java. It uses Android's built-in `PdfRenderer` for PDFs and [Apache POI](https://poi.apache.org/) for legacy Microsoft Office formats.

## License

[MIT](LICENSE)
