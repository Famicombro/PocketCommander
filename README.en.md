# Pocket Commander

[Русский](README.md) · **English**

Pocket Commander is a file manager for Android handhelds such as the Retroid Pocket Classic. It runs on Android 8.0 or later without requiring Google Play services. The interface is available in English and Russian.

**Version 1.0.0 · Build 238** · Free, with no ads or subscriptions.

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/dual-panel.png"><img src="docs/screenshots/dual-panel.png" alt="L1 and R1 side by side" width="100%"></a><br>L1 and R1 side by side</td>
    <td width="50%" align="center"><a href="docs/screenshots/single-panel.png"><img src="docs/screenshots/single-panel.png" alt="Single-panel view" width="100%"></a><br>Single-panel view</td>
  </tr>
</table>

## Keep two folders open

**Gamepad First, Touch Second.** Open a source folder in the blue L1 panel and a destination in the red R1 panel. Select the files and choose Copy. In dual-panel mode you can see both folders. On a smaller screen, switch between them with L1 and R1. Each panel keeps its own location, cursor and selection.

- **Controls.** Remap buttons and hotkeys for your controller. Touch controls also let you work without a gamepad.
- **File management.** Copy, move, rename and delete files and folders. Search for files, save favorite folders, sort and group entries. Apply a name conflict decision to the entire batch.
- **Batch rename.** Combine file names, extensions and counters in a mask, replace text and preview the result before applying changes.
- **Checksums.** Open a file’s properties to calculate CRC32, MD5, SHA-1 and SHA-256 in one pass. Copy individual results or all four at once.
- **Appearance.** Choose a built-in theme or exchange custom palettes as `.pctheme` files. Font size and animations for each panel mode are independent of the palette. [Create a custom theme](docs/THEMES.en.md).

## Screenshots

Select a screenshot to view it at full size.

<table>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/context-menu.png"><img src="docs/screenshots/context-menu.png" alt="File actions" width="100%"></a><br>File actions</td>
    <td width="50%" align="center"><a href="docs/screenshots/batch-rename.png"><img src="docs/screenshots/batch-rename.png" alt="Batch rename preview" width="100%"></a><br>Batch rename preview</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/archive-browser.png"><img src="docs/screenshots/archive-browser.png" alt="Browsing a ZIP archive" width="100%"></a><br>Browsing a ZIP archive</td>
    <td width="50%" align="center"><a href="docs/screenshots/checksums.png"><img src="docs/screenshots/checksums.png" alt="File checksums" width="100%"></a><br>File checksums</td>
  </tr>
  <tr>
    <td width="50%" align="center"><a href="docs/screenshots/controls.png"><img src="docs/screenshots/controls.png" alt="Controller shortcuts" width="100%"></a><br>Controller shortcuts</td>
    <td width="50%" align="center"><a href="docs/screenshots/animation-settings.png"><img src="docs/screenshots/animation-settings.png" alt="Panel transitions" width="100%"></a><br>Panel transitions</td>
  </tr>
</table>

## Archives

| Format | Browse | Extract files, folders or the entire archive | Create |
|---|---|---|---|
| ZIP | Yes | Yes | Yes |
| 7z | Yes | Yes | Yes, LZMA2 or uncompressed |
| RAR / RAR5 | Yes | Yes | No |

Pocket Commander reads solid 7z and RAR archives. ZIP and 7z creation offers four compression levels. Encrypted and multi-volume archives are unsupported. You can share a file directly from ZIP. Extract files from 7z or RAR before sharing them.

## Access and backups

Use direct storage access or grant access to a folder through Android’s Storage Access Framework (SAF). Shizuku and Root are optional ways to reach certain protected folders. Access depends on Android and the document provider. Hardware testing of Root and Shizuku is incomplete. Only some physical storage failure scenarios have been tested.

Go to **Settings → Backup & restore** to export a `.pcsettings` file with preferences, button mappings, favorites and custom themes. This file is unencrypted and can contain folder paths. Keep it outside the app directory. Save your current settings before importing a backup because restoring replaces them. Android permissions must be granted separately.

## Install and update

1. Download the signed `PocketCommander-1.0.0.apk` from [GitHub Releases](https://github.com/Famicombro/PocketCommander/releases). Compare its SHA-256 with the checksum listed for that file.
2. Open the APK. If prompted, allow installation only from the trusted app you used to open it. You can revoke this permission afterwards.
3. To update, install a newer APK with the same signing certificate over the installed version. If the signatures differ, stop and check the download source. Back up your settings before considering an uninstall.

**Settings → App updates → Check for updates** queries GitHub for the latest stable release. Download and installation are manual. The check may report that the repository is unavailable while it is private.

## Build from source

Use Android Studio or a terminal. Install JDK 25, Android SDK Platform 37, Android SDK Build Tools, NDK (Side by side) 28.2.13676358 and CMake 3.22.1. Configure the SDK location in Android Studio or set `sdk.dir` in an untracked `local.properties`. The project includes Gradle Wrapper 9.6.0 and uses Android Gradle Plugin 9.5.3. The first build needs access to dependency repositories.

From the repository root in PowerShell, run

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleProfileable
```

On Linux or macOS, use `sh ./gradlew :app:assembleDebug` or substitute the other task. The debug APK is at `app/build/outputs/apk/debug/app-debug.apk`. Both variants use local debug signing and the same application ID as Release, `com.famicombro.pocketcommander`. Use an emulator or a separate development device to avoid signature conflicts.

Run `:app:testDebugUnitTest` and `:app:lintDebug` with the wrapper. For `:app:connectedDebugAndroidTest`, connect a dedicated test device or start an emulator.

### Release signing

Official builds use a private signing key that is never distributed. For an independent build, use your own keystore outside Git and cloud storage. Set only `storeFile` (absolute path with forward slashes) and `keyAlias=pocketcommander` in the ignored root file `keystore.properties`. With dependencies cached, run `./tools/assemble-release.ps1` in interactive PowerShell 7. Enter passwords only at the secure prompts. The script runs Gradle offline. A different key cannot update the official installation.

Verify the result with Android SDK Build Tools on your PATH.

```powershell
$apk = 'app/build/outputs/apk/release/app-release.apk'
apksigner verify --verbose --print-certs $apk
aapt2 dump badging $apk
Get-FileHash -Algorithm SHA256 $apk
```

Check the certificate fingerprint, application ID, version and absence of the debuggable flag. See [Android app signing](https://developer.android.com/studio/publish/app-signing).

## Licensing

Pocket Commander’s own code is copyright © 2026 Famicombro and is licensed under the [MIT License](LICENSE) (SPDX: `MIT`). Keep the copyright and permission notices when redistributing it.

Third-party libraries, themes and other materials retain their own licenses and attribution. Notices are available offline in **Licenses & credits** and in the [app assets](app/src/main/assets/). See the [UnRAR terms](app/src/main/assets/unrar-license.txt), [icon license](app/src/main/res/raw/material_icons_license.txt) and [test fixture notices](app/src/test/resources/rar/LICENSE.txt). The UnRAR terms prohibit using its source to develop a RAR-compatible archiver or recreate the RAR compression algorithm.

[Specification](SPEC.md) · [Roadmap](ROADMAP.md) · [Release readiness](RELEASE_READINESS.md) · [Controller diagnostics](CONTROLLER_DIAGNOSTICS.md) (Russian)
