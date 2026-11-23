# PDF Shelf

PDF Shelf is an offline PDF reader for Android 8.0 and later. The app interface is in Russian.

## Install

Download `PDF-Shelf-1.0.apk` from [GitHub Releases](../../releases/latest) and open it on your Android device. If Android asks for permission to install apps from that source, allow it for the app you used to open the APK.

The APK uses a debug signing key for manual installation. Its signature has been verified. The app has yet to be tested on a device.

## Features

- Import one or more PDFs using the Android file picker.
- Browse first-page thumbnails and search the library by filename.
- Turn pages with swipes or buttons, jump to a page, and zoom with pinch or double tap.
- Resume reading from the last viewed page.
- Rename, duplicate, export, share, and delete library files.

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

PDF Shelf is written in Java and uses Android's built-in `PdfRenderer` for page rendering and thumbnails. Version 1.0 supports Android.

## License

[MIT](LICENSE)
