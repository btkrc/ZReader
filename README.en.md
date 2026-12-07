# ZReader

[简体中文](README.md) · English

## About ZReader

ZReader is a lightweight, open-source Android reader for local TXT and EPUB files. It runs entirely offline and is designed for readers who value a high-quality reading experience and software security.

**Independently developed Chinese typesetting engine**

Designed for long novels, the engine handles text layout, punctuation compression, Chinese line-breaking rules, dynamic character spacing, and page alignment. It balances typesetting quality, performance, and efficient use of screen space.

**Content-based book identification**

ZReader identifies books by their SHA-256 file fingerprints, so their identity is independent of filenames and storage paths. As long as the file contents stay the same, you can relink books after renaming them, moving them, or transferring them to another device and keep your reading progress and bookmarks. Built-in local backup and restore lets you carry your reading history across devices and file locations.

**Fully offline and in control of your data**

ZReader requests no network permission and has no ads, tracking, online book sources, or cloud services. Its source code is public, and all reading data stays on your device without relying on third-party online services.

Bringing reading back to its essentials.

## Seamless migration and data recovery

ZReader's independently designed local backup and restore system lets you preserve your reading history and transfer it across devices, even when your books are stored in different locations.

- **Full backup and restore** covers bookshelf records, reading progress, bookmarks, preferences, custom chapter rules, and the bookshelf background.
- **Automatic batch relinking** matches your books after restore once you grant access to the folder containing them, so you can relink them all at once.
- **Reading data retention** preserves progress and bookmarks even when the original book files are temporarily unavailable.
- **Protection against duplicate restores** prevents duplicate books and bookmarks and preserves existing reading progress on the device.
- **Safe backup replacement** supports overwriting an existing valid backup, with integrity checks and a rollback mechanism for write failures.
- **Transactional restore** uses a persistent transaction log and rollback on failure to keep data consistent during restore.

Keep your original book files and a backup to carry your reading history forward when you switch devices, reinstall the app, or reorganize your books.

ZReader backups use the `.zreader` extension and a standard ZIP structure. They exclude the original book files and are unencrypted.

## Download and installation

ZReader supports Android 8.0 and later.

[Official website (read.zkryn.com)](https://read.zkryn.com)

[GitHub Releases](https://github.com/btkrc/ZReader/releases)

[Gitee Releases](https://gitee.com/btkrc/ZReader/releases)

*If Gitee adds a `.zip` extension to the downloaded APK, remove `.zip` and install the APK directly. No extraction is needed.*

## Build locally

### Requirements

Install Android SDK Platform 37, Build Tools 36.0.0, and JDK 25. If you use Android Studio, open the repository root and select JDK 25 as the Gradle JDK. For command-line builds, point `JAVA_HOME` to the JDK. Android Studio can write the SDK path to `local.properties`, or you can set `ANDROID_HOME`.

The first build downloads Gradle and the build dependencies. Once they are cached, you can append `--offline` to the commands.

### Build and test

Run the JVM unit tests and build the Debug APK from the repository root.

**Windows (PowerShell)**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

**Linux**

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

**macOS**

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

The Debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The app requires Android 8.0 (API 26) or later and runs fully offline.

### Build a Release APK

Build an unsigned Release APK from the repository root.

**Windows (PowerShell)**

```powershell
.\gradlew.bat :app:assembleRelease
```

**Linux**

```sh
sh ./gradlew :app:assembleRelease
```

**macOS**

```sh
sh ./gradlew :app:assembleRelease
```

The unsigned Release APK is written to `app/build/outputs/apk/release/app-release-unsigned.apk`. To install over a previously released build, use Android Studio to sign the APK with the same release key.

**Build Notes: Reproducible builds are not currently guaranteed. Due to differences in build environments, toolchains, and signing keys, the SHA-256 hash of a locally built APK may differ from that of the official release.**


## Code organization

The project uses a single `app` module, with Kotlin packages organized by responsibility.

| Location under `com.zkryn.reader` | Responsibility |
| --- | --- |
| `MainActivity.kt` | Android entry point, system window, and theme setup |
| `ui/bookshelf`, `ui/theme` | Bookshelf UI and shared Material 3 theme |
| `reader` | Chunked TXT decoding and chapter indexing, plus EPUB container, navigation, content, and resource parsing |
| `ui/reader` | Shared Chinese typesetting, table of contents, reading settings, pagination, and continuous scrolling |
| `data` | SAF file access, Room bookshelf records, and reading data |
| `backup` | Local backup and restore, book fingerprints, and source file linking |

## License

ZReader's own source code is licensed under the GNU General Public License, version 3 only (GPL-3.0-only). See [LICENSE](LICENSE) for the full English text. Third-party components retain their original copyright and license notices. The app's About page provides offline access to the project license, the third-party Apache 2.0 license, and BSD-3-Clause notices for Protobuf and RE2/J.

## About the name

The Z stands for **Zero**. Zero network access, zero ads, and zero tracking.

You can also call it **零阅** (Língyuè).

## About the author

ZReader is built and maintained by Zekalryn, an independent developer.

- Personal blog [zkryn.com](https://www.zkryn.com)
- GitHub [btkrc](https://github.com/btkrc)

Copyright © 2026 Zekalryn.
