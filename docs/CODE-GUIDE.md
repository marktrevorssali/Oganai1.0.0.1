# Oganai 1.0.1 — annotated source guide

Based on the Uganda Christian University CSC2105 Object Oriented Programming,
Advent 2026 semester project examination, Part A and Part B (pages 2–3).
The examination has five equally weighted milestones (20 marks each).

This is the Swing/Java 21 edition with bulk restoration, not the earlier JavaFX/SQLite
project. Its executable source tokens, settings format, safety checks and workflows
are unchanged. Source formatting and explanatory comments have been added, and the
included JAR has been rebuilt. M1–M5 in the comments refer to the milestones below.

## 1. Object-oriented design and UML modelling (M1)

Start in `oganai-core/src/main/java/org/oganai/core/Model.java`. The nested records
represent the actual domain objects. They are Java classes with final components,
accessor methods and generated value equality. Read their declared components for
attributes and the core service methods for behaviour and associations.

| Class or record | Main attributes / role | Relevant methods |
|---|---|---|
| `FileInfo` | path, size, modified, key | path(), size(), modified(), key() |
| `Scan` | files, warnings | files(), warnings() |
| `DuplicateGroup` | hash, files | hash(), files() |
| `Change` | kind, source, destination, hash, keeper, reason | generated accessors |
| `Plan` | title, changes | title(), changes() |
| `History` | id, batch, kind, source, destination, hash, size, time, status, message | generated accessors |
| `Settings` | dark, retentionDays, autoErase, automatic, intervalMinutes, autoFolders, protectedFolders | validated compact constructor and accessors |
| `Result` | batch, succeeded, failures | generated accessors |
| `OganaiService` | store, safety, roots, settings, latest, scanned, issued | scan(), duplicates(), duplicatePlan(), organize(), apply(), restoreSelected(), undo() |
| `Safety` | protected names, app data location, Windows helper | location(), managed(), chain(), entry() |
| `Store` | paths, settings, action states, lock | write(), save(), paths(), close() |
| `DesktopApp` | service, window, navigation and UI state | show(), review(), quarantine() |

Relationships to use when drawing the UML class diagram:

- `DesktopApp` owns one `OganaiService`; `Main` (CLI) uses an `OganaiService`.
- `OganaiService` creates one `Store` and one `Safety` and controls their lifetimes.
- `Store` creates an additional `Safety` guard and stores zero or more `History` values.
- A `Scan` aggregates 0..* `FileInfo` values; a `DuplicateGroup` aggregates 2..* files in normal detector output (the record constructor does not enforce the minimum).
- A `Plan` aggregates 0..* `Change` values; a `Change` refers to one source `FileInfo` and 0..1 keeper `FileInfo`.
- `DesktopApp.Usage` extends `JPanel` (generalization); anonymous table/worker classes extend Swing base classes.
- `OganaiService`, `Safety` and `Store` implement `AutoCloseable` (interface realization, not a domain superclass hierarchy).

Assumptions: an explicitly registered local folder is the management boundary;
exact duplicates are inferred from full SHA-256 matches after size/sample filtering;
unsafe, inaccessible and redirected paths are skipped or rejected. Cloud placeholders
are deliberately skipped on Windows. The class diagram and UML documentation must
still be submitted separately as the examination specifies; these notes help draw
an accurate diagram from the code.

## 2. Encapsulation and abstraction (M2)

Study `OganaiService.java` (private fields, `roots()`, `saveSettings()`, `apply()`),
`Model.java` (immutable records and validated `Settings`) and `Safety.java`.
The desktop and CLI use public service methods instead of direct journal mutation.
`roots()` returns an unmodifiable copy; record collections are defensively copied.
Invalid retention ranges, negative installer ages, protected paths, overlapping
roots, stale previews and invalid selection indices are rejected at appropriate
boundaries. Some value records do not validate every possible component and Store
has package-private state: do not claim that every field is private or every
record enforces all domain invariants.

## 3. Inheritance and code reusability (M3)

In `DesktopApp.java`, `Usage extends JPanel` and overrides `paintComponent`.
The anonymous Swing table models, tables, renderers and workers also reuse base
classes and override selected methods. Inheritance saves the work of implementing
painting, rendering and event lifecycle infrastructure from scratch. One risk is
fragile coupling to a base class: a subclass that ignores the base painting contract
can break rendering. `Usage` calls `super.paintComponent(g)` and adds its own chart;
file-management logic is composed in `OganaiService` instead of inheriting UI classes.

**Remaining requirement:** the examination asks for a meaningful hierarchy natural to
the chosen domain (base class and specialized subclasses). The above hierarchy is
real, but UI-specific. The current file-management domain uses records, enums,
interfaces and composition, not an application-defined domain superclass and its
specialized subclasses. To strengthen M3, a future refactor could introduce an
abstract `KeepStrategy` with `OldestKeepStrategy` and `NewestKeepStrategy`, reusing
common keeper-selection/tie-breaking logic. This is a suggestion, not implemented
code in this annotated package. Do not present it as an existing feature.

## 4. Polymorphism and flexible behaviour (M4)

`OganaiService.keeper()` selects a `Comparator<FileInfo>` for the chosen policy;
`min()` invokes the selected comparator through the common interface. The GUI
passes `this::progress` to a `Consumer<String>` parameter while the CLI passes
`QUIET`, so the same engine can report progress or ignore it without changing the
algorithm. Swing invokes the overridden `paintComponent`, `isCellEditable`,
`getColumnClass`, `doInBackground` and `done` methods through base types. These are
actual examples of interface-based polymorphism and runtime method overriding.

To defend the design, explain that using a common contract reduces coupling. The
keeper method still uses a switch to select its comparator, so adding a new policy
currently requires editing that selection logic; do not claim fully plug-in strategies.

## 5. Testing, data integrity and presentation (M5)

Read `EngineTests.java` and `GuiCheck.java`. They use isolated disposable libraries.
The 17 engine tests cover categorization, read-only scanning, path protection,
redirects, duplicates, stale content, collision handling, quarantine, undo,
retention, automation, session locking, preview validation, interrupted action recovery
and bulk restore. The GUI integration test exercises selection, sorting, filtering,
confirmation and restoration of four files. See `TEST-RESULTS.txt` for the rerun.

The most important integrity methods to explain are `verify()`, `stableHash()`,
`apply()`, `reverse()`, `recover()`, `restoreSelected()` and `Store.write()`. The
journal writes intent before file moves, uses a content check before reversing them,
and marks ambiguous interruptions for inspection. No replace option is passed to
user-file moves. These measures reduce risk but do not eliminate all external
filesystem races or guarantee recovery from every hardware failure.

For a live demonstration, use copies in a dedicated test folder: register and scan,
find duplicates, choose a keeper, preview selected changes, apply, select all in
Quarantine, restore, organize a mixed folder, and undo the resulting batch.
Show the relevant commented source alongside the behaviour. `test.bat` runs the
engine tests on Windows; verify your Windows build and workflow before presenting.

The PDF examination also requires a physical presentation and submission of slides
and project documentation via UCU Moodle after presenting. This source-commenting
update is not a replacement for those deliverables.
