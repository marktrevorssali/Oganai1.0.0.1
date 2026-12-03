# Oganai 1.0.1

**Your files, in order.** A local file organizer and exact-duplicate finder for Windows 10 and 11, x64.

Oganai reviews proposed changes before touching your files, moves removed files into quarantine, and records reversible actions in a durable activity journal. It does not upload files or require an account.

## Start here

1. Extract the entire downloaded ZIP into a normal folder you own, such as `Documents\Oganai` (not a protected system folder).
2. Double-click `run.bat` to launch the included, precompiled app. It uses a suitable Java 21+ JDK or downloads a checksum-verified Eclipse Temurin 21 x64 JDK to `.tools` on the first run. An internet connection is needed if a JDK is not present.
3. For a self-contained Windows application with `.exe` launchers, double-click `build.bat`. It compiles all source files, runs the engine tests, creates the launchers and packages a portable ZIP. You do not need to install Maven or any libraries.
4. Open Oganai, add a small test folder first, then scan and preview. Keep an independent backup of important files.

| Build output | What it is |
|---|---|
| `ready\Oganai.jar` | Precompiled Java 21 desktop application, included in this download |
| `dist\Oganai\Oganai.exe` | Windows desktop launcher (generated on Windows) |
| `dist\Oganai\oganai-cli.exe` | Windows CLI launcher (generated on Windows) |
| `dist\Oganai-1.0.1-portable.zip` | Self-contained app directory and Java runtime, generated on Windows |
| `dist\installer\Oganai-1.0.1.exe` | Optional per-user installer (generated on Windows, name may vary by JDK) |

For the optional installer, install WiX Toolset 3.14 from its official releases: https://github.com/wixtoolset/wix3/releases. Open Command Prompt in the extracted project and run `build.bat -Installer`. JDK 21 is recommended for WiX 3 compatibility. The installer is intended to add a Start menu entry and desktop shortcut, with per-user installation. Uninstalling leaves Oganai's data alone. The application is unsigned; Windows may display SmartScreen or organizational policy warnings. Only run it if you trust the source and your device policy permits it.

`test.bat` compiles and runs the engine regression tests without packaging. `build.bat -NoPause` builds without waiting for a keypress. First JDK download is roughly 200 MB; there are no other runtime dependencies.

## What is new in 1.0.1

A redesigned light/dark workspace, clearer navigation, readable file tables, and bulk restoration in Quarantine. The journal format, storage location and safety engine are compatible with the supplied 1.0.0 project. Close the old app and back up `%LOCALAPPDATA%\Oganai` before upgrading. Extract this version to a new folder so you do not launch an older `dist` executable. No SQLite or Maven dependency is needed.

## Using Oganai

- **Overview (Ctrl+1):** folder count, scan count, quarantine count, category storage chart and scan warnings.
- **Folders (Ctrl+2):** register Downloads, Documents, Desktop or another folder; overlapping registrations and drive roots are refused. Removing a folder does not remove files. Re-register it to undo or restore earlier actions involving that folder.
- **Duplicates (Ctrl+3):** scan and find identical content. Choose oldest, newest or shortest path as a default keeper, or select the keeper in each group. Review the proposed quarantine list and untick anything you want to keep.
- **Organize (Ctrl+4):** choose a registered root. Files are sorted into Documents, Images, Videos, Audio, Archives, Installers, Code or Other. Top-level only by default; recursive sorting is optional and may flatten subfolders. Empty-file or old-installer quarantine is opt-in. Review destinations before applying.
- **Quarantine (Ctrl+5):** select one or many files using Ctrl+click, Shift+click, Ctrl+A or Select all. Search by filename or original folder; Select all selects only the displayed results. Clear search to select every file. Click Restore selected and confirm the count. A numbered suffix avoids overwriting existing files. Failed restorations are reported individually; the other selected files continue. Permanent erasure remains single-file only and requires confirmation.
- **Activity (Ctrl+6):** actions are grouped by batch. Open details to view outcomes and reasons; undo selected batches. Files changed after they were moved are not overwritten or automatically restored.
- **Settings (Ctrl+7):** dark theme, retention period, extra protected paths and optional automatic tidying. Automatic tidying is off by default and only organizes top-level files in explicitly selected registered folders. It does not quarantine files. Retention is 30 days by default, but automatic permanent erasure must be explicitly enabled separately. Both automatic functions run while the desktop app is open. They pause during review and other active operations.

## CLI

After building, open a terminal in `dist\Oganai` and use the CLI (in PowerShell prefix local executables with `.\`). Alternatively use `oganai-cli.bat` from the project directory after Java is available. Close the desktop app first; an exclusive session lock prevents simultaneous modifications.

```bat
oganai-cli.exe library add "C:\Users\you\Downloads"
oganai-cli.exe library list
oganai-cli.exe scan
oganai-cli.exe dupes --keep oldest
oganai-cli.exe dupes --keep oldest --apply
oganai-cli.exe organize "C:\Users\you\Downloads" --installers-older-than 60
oganai-cli.exe organize "C:\Users\you\Downloads" --installers-older-than 60 --apply
oganai-cli.exe quarantine
oganai-cli.exe activity
oganai-cli.exe undo
oganai-cli.exe undo --apply
oganai-cli.exe restore <quarantine-id> --apply
oganai-cli.exe erase <quarantine-id> --apply --confirm-erase
oganai-cli.exe overview
```

Without `--apply`, file-changing commands are dry runs. `library add/remove` only update registration preferences. `undo` without `--apply` previews the latest undoable batch. A batch ID can be supplied explicitly. `--recursive` and `--empty-files` are optional organize flags. `retention --apply` runs the already-enabled retention policy. CLI planning commands rescan the registered folders to avoid stale scan state. Use `--help` to list commands.

## Safety and data

- No unreviewed manual changes. An engine-issued preview is required to apply changes; selected actions only are executed. Automatic moves require separate settings consent.
- No direct deletion of ordinary files: duplicate removal and optional empty/installer cleanup move them into quarantine. Only confirmed erasure of quarantined entries (or separately authorized retention) is permanent.
- Existing destinations are never intentionally replaced. Collision suffixes are allocated during preview; a destination occupied after preview is skipped instead of changing the approved destination. Restore also allocates a collision suffix.
- Drive roots, Windows, Program Files, Program Files (x86), ProgramData, AppData, $Recycle.Bin, System Volume Information, .git, .ssh, .gnupg, Oganai data and user-protected locations are refused. System folder names are conservatively blocked in any path segment.
- Symlinks, junctions, reparse points, offline and recall-on-access entries are skipped. Windows attributes are checked with a persistent local PowerShell process; if the check fails, the entry is skipped. Cloud-only placeholders are not intentionally hydrated. This conservatively skips even locally available reparse-marked files.
- Scan snapshots track file size, modification time and file key where available. Duplicate detection uses size, partial hash, then full SHA-256. Duplicate group members and keepers are checked again before planning and before applying. All move sources are hashed when previewed and checked before execution.
- Every planned file attempt is journaled, including errors. An intent entry is forced to disk before the file move. Interrupted operations are reconciled on startup if unambiguous; ambiguous states are marked ATTENTION for manual inspection without deleting anything. The journal is not a replacement for an independent backup.
- Data location: `%LOCALAPPDATA%\Oganai`, with `settings.properties`, `quarantine\`, `logs\activity.tsv` and `session.lock`. On non-Windows hosts the fallback is `~/.oganai`. Do not remove or edit these files while using Oganai; preserve them when migrating or troubleshooting.
- Never use the organizer on a folder being heavily modified by another process. Filesystem safety checks are best-effort against concurrent external changes; a hostile process can race ordinary filesystem checks. Locked files, network/storage errors and unsupported cross-volume moves may be skipped or marked ATTENTION. Do not delete a manually recovered copy until verified.

## Implementation and verification

This is a working Java 21 implementation created from the supplied design specification, not a recovery of the original source tree (only a README/architecture excerpt and file listing were supplied). To allow local compilation and testing without unavailable third-party downloads, this implementation uses Java Swing instead of JavaFX, the JDK compiler and jpackage instead of Maven, and a durable local journal/settings store instead of SQLite. The project keeps the core, CLI, UI and packaging separation. The overview uses a category bar chart rather than a squarified treemap. There is no bundled proprietary or third-party font; system fonts are used. There is no tray/background service; keep the app open for automation. Scan/hash results are kept in memory and recomputed on fresh scans. See `docs/ARCHITECTURE.md` and `docs/TEST-RESULTS.txt`.

The JAR, core tests and CLI were compiled and exercised on Java 21 in a Linux build environment. Native Windows `.exe` files, the Windows reparse attribute helper, first-run JDK download, WiX installer and SmartScreen behavior cannot be verified here. Run `test.bat` and test on disposable copies of files on your Windows PC before managing important data. This package does not contain a Windows executable or runtime until `build.bat` creates them.

## Commented source edition

The Java sources include explanatory comments aligned to CSC2105 examination milestones M1–M5. See `docs/CODE-GUIDE.md` for the class catalogue, relationship multiplicities, OOP evidence and the remaining domain-inheritance requirement. Comments and whitespace do not change application logic. The precompiled JAR has been rebuilt and the engine and GUI tests rerun.
