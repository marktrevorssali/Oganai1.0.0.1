# Oganai architecture

## Components

```
Swing desktop  ─┐
                ├── OganaiService ── Safety / Store / Model ── Local filesystem
CLI Main       ─┘
```

- `oganai-core`: UI-independent domain records, centralized service facade, Windows and cross-platform path policy, file hashing, planning, journal and settings.
- `oganai-cli`: terminal commands with dry-run behavior and an explicit `--apply` boundary for file changes.
- `oganai-ui`: seven-page Swing UI, shared service, selectable preview table, background SwingWorker jobs, light/dark palettes and in-process maintenance timer.
- `packaging`: original ICO and CLI launcher properties. `build.ps1` bootstraps an x64 JDK if needed, compiles and tests source, then packages native Windows launchers and runtime with jpackage.

## Plan and action lifecycle

1. Scan registered roots, checking each entry before descending. Skip unavailable and protected files with a warning.
2. Duplicate detection first groups by size, then SHA-256 of the beginning and end (64 KiB segments), then full SHA-256. Recheck metadata around each hash. No persistent hash cache is used.
3. Generate an immutable preview with source snapshots, expected hashes, keepers (for duplicate removal), destinations, and reasons. Reserve destinations to avoid intra-plan collisions. The service remembers plan identity; an unissued or superseded plan cannot be applied.
4. Revalidate the source, destination and keeper; append and force a PENDING journal record; move the file without a replace option; append DONE. A failure is logged and processing continues when the journal is writable. If a journal write fails, the operation stops rather than making untracked changes.
5. On restart, recover an unambiguous completed move by checking the destination hash and absence of the source. If both copies exist, or the outcome is ambiguous, mark ATTENTION. The app does not erase uncertain files.
6. Undo/restore in reverse batch order, verifying the moved file still matches its stored hash. Allocate a new name when needed. Journal intent before the reverse operation. An interrupted restore that cannot be confidently reconciled is marked ATTENTION.

## Persistence

A process-exclusive lock prevents simultaneous CLI and UI sessions. Settings are stored in Java Properties using a forced temporary file and atomic replacement where supported. The activity journal is an append-only UTF-8 TSV; paths and messages are URL-safe Base64 to avoid delimiter ambiguity. Each row contains action ID, batch ID, kind, source, destination, SHA-256, bytes, timestamp, status, and message. The last record for an action represents its current state. Corrupt journal data fails closed. The data location is protected from user-managed scans. No external server, telemetry, or networking is used by the application. The build script alone may download a JDK.

## Scope and tradeoffs

This implementation preserves the supplied core workflow and project split but uses standard-library Java (Swing + journal, not JavaFX + SQLite). This avoids third-party runtime dependencies and permits local verification. The portable executable image must be created on Windows using the included script. The design is intentionally conservative about Windows reparse and cloud-marked entries. Metadata and hash verification cannot eliminate all concurrent external filesystem race conditions; keep backups and avoid active working directories. Unregistered original folders must be re-registered before undo. Empty category directories created by organization may remain after undo; their contents are never recursively deleted.

## Version 1.0.1: bulk restoration

The Quarantine view converts selected table view indices to model indices before collecting immutable history IDs. The service restores each unique selected ID via the existing restore and reverse methods, preserving protection, hash checks, collision-safe naming and journal transitions. Failures are collected per item. The existing data format is unchanged. Search and selection remain presentation-layer concerns.
