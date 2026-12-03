package org.oganai.core;
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import static org.oganai.core.Model.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
/** Single service shared by both front ends. All public operations are serialized. */
// M1/M2 - Facade for the file-management domain. Both interfaces call this same service.
// It owns a Store and Safety instance and manages many registered paths and issued plans.
// Private state and synchronized operations centralize validation and serialize mutations.
// AutoCloseable provides a shared resource-release contract; it is interface implementation.
public final class OganaiService implements AutoCloseable {
    // Internal collaborators and registered folder state. Front ends do not modify these directly.
    private final Store store;
    private final Safety safety;
    private final Set<Path> roots;
    private Settings settings;

    // Tracks the current scan and the exact plan instances issued by this service. Identity-based
    // tracking rejects an equivalent-looking plan constructed outside the planning methods.
    private Scan latest=new Scan(List.of(), List.of());
    private boolean scanned=false;
    private final Set<Plan> issued=Collections.newSetFromMap(new IdentityHashMap<>());

    // Use the Windows local application data directory, or a local home-directory fallback.
    public static Path defaultData() {
        String local=System.getenv("LOCALAPPDATA");
        return local==null||local.isBlank()?Path.of(System.getProperty("user.home"), ".oganai"):Path.of(local, "Oganai");
    }

    // Construct the storage and safety collaborators, load persisted settings and recover interrupted
    // actions. Release resources if initialization fails after the store has opened.
    public OganaiService(Path data)throws IOException {
        store=new Store(data);
        safety=new Safety(store.data);
        roots=store.paths("roots");
        try {
            settings=new Settings(Boolean.parseBoolean(store.prefs.getProperty("dark", "false")), Integer.parseInt(store.prefs.getProperty("retention", "30")), Boolean.parseBoolean(store.prefs.getProperty("autoErase", "false")), Boolean.parseBoolean(store.prefs.getProperty("automatic", "false")), Integer.parseInt(store.prefs.getProperty("interval", "60")), store.paths("autoFolders"), store.paths("protected"));
            recover();
        } catch (IOException|RuntimeException ex) {
            close();
            throw ex;
        }
    }

    //ENCAPSULATION
    // M2 - Return an unmodifiable copy so clients cannot add/remove roots without validation.
    public synchronized Set<Path> roots() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(roots));
    }

    // Expose the immutable settings value rather than writable configuration internals.
    public synchronized Settings settings() {
        return settings;
    }

    // Expose the data location for diagnostics and opening the activity log folder.
    public Path data() {
        return store.data;
    }

    // M2/M5 - Normalize and validate the path, reject links/protected or overlapping folders,
    // then persist the registration. Invalidate previously issued previews.
    public synchronized void addFolder(Path p)throws IOException {
        p=Safety.abs(p);
        safety.location(p, settings.protectedFolders());
        safety.chain(p);
        if (!Files.isDirectory(p, NOFOLLOW_LINKS))throw new IOException("Not a folder: "+p);
        for (Path r:roots)if (p.startsWith(r)||r.startsWith(p))throw new IOException("Folder overlaps a registered folder: "+r);
        roots.add(p);
        store.paths("roots", roots);
        store.save();
        scanned=false;
        issued.clear();
    }

    // Unregister a folder without deleting its contents; remove it from automatic tidying too.
    // A previous scan or plan can no longer be applied.
    public synchronized void removeFolder(Path p)throws IOException {
        roots.remove(Safety.abs(p));
        Set<Path> enabled=new LinkedHashSet<>(settings.autoFolders());
        enabled.retainAll(roots);
        settings=new Settings(settings.dark(), settings.retentionDays(), settings.autoErase(), settings.automatic(), settings.intervalMinutes(), enabled, settings.protectedFolders());
        store.paths("autoFolders", enabled);
        store.paths("roots", roots);
        store.save();
        scanned=false;
        issued.clear();
    }

    // Validate that automation targets only registered roots and protection paths are absolute.
    // Persist the configuration and invalidate the scan and plans after a policy change.
    public synchronized void saveSettings(Settings s)throws IOException {
        if (!roots.containsAll(s.autoFolders()))throw new IOException("Automatic folders must be registered");
        for (Path p:s.protectedFolders()) {
            if (!p.isAbsolute())throw new IOException("Protected path must be absolute");
        }
        store.prefs.setProperty("dark", Boolean.toString(s.dark()));
        store.prefs.setProperty("retention", Integer.toString(s.retentionDays()));
        store.prefs.setProperty("autoErase", Boolean.toString(s.autoErase()));
        store.prefs.setProperty("automatic", Boolean.toString(s.automatic()));
        store.prefs.setProperty("interval", Integer.toString(s.intervalMinutes()));
        store.paths("autoFolders", s.autoFolders());
        store.paths("protected", s.protectedFolders());
        store.save();
        settings=s;
        scanned=false;
        issued.clear();
    }

    // Centralize the current registered-root and protection checks for all file actions.
    private void managed(Path p)throws IOException {
        safety.managed(p, roots, settings.protectedFolders());
    }

    // Read metadata without following the final symbolic link; reject non-regular files.
    private FileInfo info(Path p)throws IOException {
        var a=Files.readAttributes(p, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!a.isRegularFile())throw new IOException("Not a regular file: "+p);
        return new FileInfo(p, a.size(), a.lastModifiedTime().toMillis(), Objects.toString(a.fileKey(), ""));
    }

    // M5 - Re-read metadata before trusting a scanned file. A changed size, modification time
    // or available file key makes the snapshot stale; hashing separately verifies contents.
    private void verify(FileInfo f)throws IOException {
        managed(f.path());
        FileInfo now=info(f.path());
        if (now.size()!=f.size()||now.modified()!=f.modified()||(!f.key().isEmpty()&&!now.key().equals(f.key())))throw new IOException("Changed since scan: "+f.path());
    }

    // Traverse registered folders with a stack. Check each entry before descending, skip
    // unsafe/inaccessible items with warnings, and collect metadata without moving files.
    //-ABSTRACTION-// M4 - Consumer<String> abstracts progress reporting: UI and CLI supply different callbacks.
    public synchronized Scan scan(Consumer<String> progress) {
        List<FileInfo> files=new ArrayList<>();
        List<String>warnings=new ArrayList<>();
        for (Path root:roots) {
            try {
                managed(root);
                if (!Files.isDirectory(root, NOFOLLOW_LINKS))throw new IOException("Folder unavailable");
                Deque<Path> pending=new ArrayDeque<>();
                pending.push(root);
                while (!pending.isEmpty()) {
                    Path path=pending.pop();
                    try {
                        safety.location(path, settings.protectedFolders());
                        safety.entry(path);
                        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                            if (!path.toRealPath().equals(path))throw new IOException("Redirected directory");
                            progress.accept("Scanning "+path);
                            try(DirectoryStream<Path> children=Files.newDirectoryStream(path)) {
                                for (Path child:children)pending.push(child);
                            }
                        } else files.add(info(path));
                    } catch (IOException|DirectoryIteratorException ex) {
                        warnings.add(path+": "+ex.getMessage());
                    }
                }
            } catch (IOException e) {
                warnings.add(root+": "+e.getMessage());
            }
        }
        latest=new Scan(files, warnings);
        issued.clear();
        scanned=true;
        return latest;
    }

    // Return the most recent immutable scan snapshot for display.
    public synchronized Scan latest() {
        return latest;
    }

    // Reject planning and duplicate analysis until a scan has been performed.
    private void requireScan()throws IOException {
        if (!scanned)throw new IOException("Scan folders first.");
    }

    // Read the entire file in bounded-size blocks and produce a hexadecimal SHA-256 digest.
    // The stream is closed automatically; content need not fit in memory.
    private String hash(Path p)throws IOException {
        try {
            MessageDigest d=MessageDigest.getInstance("SHA-256");
            try(var in=Files.newInputStream(p, NOFOLLOW_LINKS)) {
                byte[] b=new byte[128*1024];
                int n;
                while ((n=in.read(b))!=-1)d.update(b, 0, n);
            }
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Validate metadata before and after reading the full digest to detect intervening changes.
    private String stableHash(FileInfo f)throws IOException {
        verify(f);
        String h=hash(f.path());
        verify(f);
        return h;
    }

    // Quick candidate filter: hash a beginning block and, for larger files, a later block.
    // This is not proof of equality; a complete digest is still required.
    private String partial(FileInfo f)throws IOException {
        verify(f);
        try {
            MessageDigest d=MessageDigest.getInstance("SHA-256");
            try(var c=Files.newByteChannel(f.path(), Set.of(StandardOpenOption.READ, NOFOLLOW_LINKS))) {
                int block=65536;
                var b=java.nio.ByteBuffer.allocate(block);
                long[] offsets=f.size()<=block?new long[] {
                    0
                }:new long[] {
                    0, Math.max(block, f.size()-block)
                };
                for (long o:offsets) {
                    c.position(o);
                    b.clear();
                    while (b.hasRemaining()&&c.read(b)>0) {
                    }
                    b.flip();
                    d.update(b);
                }
            }
            verify(f);
            return HexFormat.of().formatHex(d.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Three-stage duplicate detection: group by size, then sampled SHA-256, then full SHA-256.
    // Read failures are recorded as warnings, not assumed to be duplicate matches.
    public synchronized List<DuplicateGroup> duplicates(Consumer<String> progress)throws IOException {
        requireScan();
        /* Stage 1: same byte count is necessary, but not sufficient, for identical contents. */
        Map<Long, List<FileInfo>> sizes=new HashMap<>();
        for (FileInfo f:latest.files())sizes.computeIfAbsent(f.size(), k->new ArrayList<>()).add(f);
        List<DuplicateGroup> result=new ArrayList<>();
        List<String> errors=new ArrayList<>();
        for (var list:sizes.values()) {
            if (list.size()<2)continue;
            /* Stage 2: sample only the size-collision candidates to reduce full-file reads. */
            Map<String, List<FileInfo>> partials=new HashMap<>();
            for (var f:list)try {
                progress.accept("Checking "+f.path());
                partials.computeIfAbsent(partial(f), k->new ArrayList<>()).add(f);
            } catch (IOException e) {
                errors.add(f.path()+": "+e.getMessage());
            }
            for (var group:partials.values()) {
                if (group.size()<2)continue;
                /* Stage 3: compare complete SHA-256 digests before creating duplicate groups. */
                Map<String, List<FileInfo>> full=new HashMap<>();
                for (var f:group)try {
                    full.computeIfAbsent(stableHash(f), k->new ArrayList<>()).add(f);
                } catch (IOException e) {
                    errors.add(f.path()+": "+e.getMessage());
                }
                for (var en:full.entrySet())if (en.getValue().size()>1)result.add(new DuplicateGroup(en.getKey(), en.getValue().stream().sorted(Comparator.comparing(f->f.path().toString())).toList()));
            }
        }
        if (!errors.isEmpty()) {
            List<String>w=new ArrayList<>(latest.warnings());
            w.addAll(errors);
            latest=new Scan(latest.files(), w);
        }
        result.sort(Comparator.comparingLong((DuplicateGroup g)->g.files().getFirst().size()).reversed());
        return result;
    }

    // M4 - Choose a Comparator implementation for oldest, newest or shortest path.
    //-POLYMORPHISM- All comparators share the same interface, with a path tie-break for deterministic selection.
    public static FileInfo keeper(DuplicateGroup g, Keep keep) {
        Comparator<FileInfo> c=switch (keep) {
            case OLDEST->Comparator.comparingLong(FileInfo::modified);
            case NEWEST->Comparator.comparingLong(FileInfo::modified).reversed();
            case SHORTEST_PATH->Comparator.comparingInt(f->f.path().toString().length());
        };
        return g.files().stream().min(c.thenComparing(f->f.path().toString())).orElseThrow();
    }

    // Reconfirm every candidate against the latest scan and full digest. Keep the chosen copy
    // and propose quarantine only for the other copies. No file is moved in this method.
    public synchronized Plan duplicatePlan(List<DuplicateGroup> groups, Map<String, Path> chosen, Keep keep)throws IOException {
        requireScan();
        List<Change> changes=new ArrayList<>();
        for (var g:groups) {
            if (g.files().size()<2)continue;
            for (var candidate:g.files()) {
                if (!latest.files().contains(candidate)||!stableHash(candidate).equals(g.hash()))throw new IOException("Duplicate group changed; scan again: "+candidate.path());
            }
            FileInfo k=chosen.containsKey(g.hash())?g.files().stream().filter(f->f.path().equals(chosen.get(g.hash()))).findFirst().orElseThrow():keeper(g, keep);
            for (var f:g.files())if (!f.path().equals(k.path()))changes.add(new Change(Kind.QUARANTINE, f, null, g.hash(), k, "Identical content; keep "+k.path()));
        }
        return issue(new Plan("Duplicate cleanup", changes));
    }

    // Build an organization preview for one registered folder. Validate installer age and
    // reserve unique destination names; automatic mode excludes quarantine actions.
    public synchronized Plan organize(Path root, int installerDays, boolean emptyFiles, boolean recursive, boolean automatic, Consumer<String> progress)throws IOException {
        requireScan();
        root=Safety.abs(root);
        if (!roots.contains(root))throw new IOException("Select a registered folder");
        managed(root);
        if (installerDays<0)throw new IOException("Installer age cannot be negative");
        List<Change> changes=new ArrayList<>();
        List<String> warnings=new ArrayList<>(latest.warnings());
        Set<Path> reserved=new HashSet<>();
        long cutoff=Instant.now().minus(Duration.ofDays(installerDays)).toEpochMilli();
        for (FileInfo f:latest.files()) {
            if (!f.path().startsWith(root))continue;
            if (!recursive&&!f.path().getParent().equals(root))continue;
            String cat=category(f.path());
            Path dest=root.resolve(cat).resolve(f.path().getFileName());
            boolean quarantine=!automatic&&((emptyFiles&&f.size()==0)||(installerDays>0&&cat.equals("Installers")&&f.modified()<cutoff));
            if (!quarantine&&f.path().getParent().equals(dest.getParent()))continue;
            try {
                progress.accept("Planning "+f.path());
                if (!quarantine) {
                    managed(dest);
                    dest=available(dest, reserved);
                    reserved.add(dest);
                }
                changes.add(new Change(quarantine?Kind.QUARANTINE:Kind.MOVE, f, quarantine?null:dest, stableHash(f), null, quarantine?(f.size()==0?"Empty file":"Old installer"):cat));
            } catch (IOException e) {
                warnings.add(f.path()+": "+e.getMessage());
            }
        }
        latest=new Scan(latest.files(), warnings);
        return issue(new Plan("Organize "+root, changes));
    }

    // Register the exact generated plan object, then return it for review.
    private Plan issue(Plan p) {
        issued.add(p);
        return p;
    }

    // M5 - Find an unused destination, adding (1), (2), etc. before the extension.
    // Reserved names also prevent two actions in one preview from targeting the same path.
    private static Path available(Path p, Set<Path> reserved)throws IOException {
        String name=p.getFileName().toString();
        int dot=name.lastIndexOf('.');
        String base=dot>0?name.substring(0, dot):name, ext=dot>0?name.substring(dot):"";
        Path q=p;
        for (int i=1; i<100000; i++) {
            if (Files.notExists(q, NOFOLLOW_LINKS)&&!reserved.contains(q))return q;
            if (!Files.exists(q, NOFOLLOW_LINKS)&&!Files.notExists(q, NOFOLLOW_LINKS))throw new IOException("Cannot check destination "+q);
            q=p.resolveSibling(base+" ("+i+")"+ext);
        }
        throw new IOException("Too many name collisions");
    }

    // Require a quarantine destination to be a direct child of the application vault;
    // inspect the path chain to avoid redirected storage.
    private void vault(Path p)throws IOException {
        p=Safety.abs(p);
        if (!p.getParent().equals(store.quarantine))throw new IOException("Invalid quarantine path");
        safety.chain(p);
    }

    // Create a new history value with the same action identity and a different status/message.
    private History status(History h, String state, String message) {
        return new History(h.id(), h.batch(), h.kind(), h.source(), h.destination(), h.hash(), h.size(), h.time(), state, message);
    }

    // Verify an existing journal destination is a regular file with the expected size and digest.
    private boolean matches(Path p, History h)throws IOException {
        if (!Files.exists(p, NOFOLLOW_LINKS))return false;
        safety.chain(p);
        return Files.isRegularFile(p, NOFOLLOW_LINKS)&&Files.size(p)==h.size()&&hash(p).equals(h.hash());
    }

    // M5 - Reconcile pending actions after restart. Mark clearly completed moves DONE,
    // clear pre-move failures as FAILED, and ambiguous restores/actions as ATTENTION.
    // Recovery records the outcome; it does not erase uncertain files.
    private void recover()throws IOException {
        for (History h:new ArrayList<>(store.history.values())) {
            if (!h.status().equals("PENDING")&&!h.status().equals("ERASE_PENDING")&&!h.status().equals("RESTORE_PENDING"))continue;
            try {
                managed(h.source());
                if (h.kind()==Kind.MOVE)managed(h.destination());
                else vault(h.destination());
                boolean source=Files.exists(h.source(), NOFOLLOW_LINKS), dest=Files.exists(h.destination(), NOFOLLOW_LINKS);
                if (h.status().equals("ERASE_PENDING")) {
                    store.write(status(h, dest?"DONE":"ERASED", "Recovered interrupted erase"));
                } else if (h.status().equals("RESTORE_PENDING")) {
                    store.write(status(h, "ATTENTION", "Interrupted restore; inspect both locations before taking action"));
                } else if (!source&&dest&&matches(h.destination(), h)) {
                    store.write(status(h, "DONE", "Recovered completed move"));
                } else if (source&&!dest) {
                    store.write(status(h, "FAILED", "Interrupted before move"));
                } else store.write(status(h, "ATTENTION", "Interrupted action; inspect both locations; no files removed by recovery"));
            } catch (IOException e) {
                store.write(status(h, "ATTENTION", "Recovery blocked: "+e.getMessage()));
            }
        }
    }

    // M2/M5 - Apply only selected indices in a service-issued preview, once. Check the
    // selection, keeper, source and destination before any move, and journal each action.
    // Return the batch ID, success count and individual failures; do not overwrite files.
    public synchronized Result apply(Plan plan, Collection<Integer> selected, Consumer<String> progress)throws IOException {
        if (!issued.remove(plan))throw new IOException("Plan is stale or was not generated by Oganai. Preview again.");
        String batch=UUID.randomUUID().toString();
        int ok=0;
        List<String> fail=new ArrayList<>();
        /* Validate every index and prevent a duplicate keeper from also being removed. */
        Set<Path> sources=new HashSet<>();
        for (int i:selected) {
            if (i<0||i>=plan.changes().size())throw new IOException("Invalid selection");
            if (!sources.add(plan.changes().get(i).source().path()))throw new IOException("Duplicate source selection");
        }
        for (int i:selected) {
            Change c=plan.changes().get(i);
            if (c.keeper()!=null&&sources.contains(c.keeper().path()))throw new IOException("Cannot remove a selected duplicate keeper");
        }
        for (int i:selected) {
            Change c=plan.changes().get(i);
            Path src=c.source().path();
            Path dest=c.destination();
            History h=null;
            try {
                progress.accept("Applying "+src);
                if (!stableHash(c.source()).equals(c.hash()))throw new IOException("Content changed after preview");
                if (c.keeper()!=null) {
                    if (c.kind()!=Kind.QUARANTINE||!stableHash(c.keeper()).equals(c.hash()))throw new IOException("Keeper changed after preview");
                }
                String id=UUID.randomUUID().toString();
                if (c.kind()==Kind.QUARANTINE) {
                    dest=store.quarantine.resolve(id);
                    vault(dest);
                } else {
                    if (dest==null)throw new IOException("Missing destination");
                    managed(dest);
                    if (!Files.notExists(dest, NOFOLLOW_LINKS))throw new IOException("Preview destination is now occupied; preview again");
                }
                /* Write intent before touching the source; startup recovery can inspect an interrupted move. */
                h=new History(id, batch, c.kind(), src, dest, c.hash(), c.source().size(), System.currentTimeMillis(), "PENDING", c.reason());
                store.write(h);
                if (c.kind()==Kind.MOVE) {
                    Files.createDirectories(dest.getParent());
                    managed(dest);
                } else vault(dest);
                verify(c.source());
                if (!Files.notExists(dest, NOFOLLOW_LINKS))throw new IOException("Destination is occupied");
                /* No REPLACE_EXISTING option: a destination conflict fails instead of overwriting. */
                Files.move(src, dest);
                store.write(status(h, "DONE", c.reason()));
                ok++;
            } catch (IOException|RuntimeException e) {
                String msg=src+": "+e.getMessage();
                fail.add(msg);
                if (h==null) {
                    h=new History(UUID.randomUUID().toString(), batch, c.kind(), src, dest==null?store.quarantine.resolve("not-moved"):dest, c.hash(), c.source().size(), System.currentTimeMillis(), "FAILED", msg);
                    store.write(h);
                } else if (Files.exists(src, NOFOLLOW_LINKS)&&Files.notExists(h.destination(), NOFOLLOW_LINKS))store.write(status(h, "FAILED", msg));
                else store.write(status(h, "ATTENTION", msg+"; inspect both locations"));
            }
        }
        scanned=false;
        issued.clear();
        return new Result(batch, ok, fail);
    }

    // Return current action states in reverse chronological order.
    public synchronized List<History> history() {
        return store.history.values().stream().sorted(Comparator.comparingLong(History::time).reversed()).toList();
    }

    // A quarantined file is a QUARANTINE action in the DONE state, not an erased or restored one.
    public synchronized List<History> quarantine() {
        return history().stream().filter(h->h.kind()==Kind.QUARANTINE&&h.status().equals("DONE")).toList();
    }

    // Validate that an action exists and remains eligible for reversal or erasure.
    private History find(String id)throws IOException {
        History h=store.history.get(id);
        if (h==null||!h.status().equals("DONE"))throw new IOException("Action is not available");
        return h;
    }

    // Shared reversal logic for restore and undo: check original location and stored digest,
    // choose an unused original name, journal intent, move back and record UNDONE.
    private void reverse(History h)throws IOException {
        managed(h.source());
        if (h.kind()==Kind.MOVE)managed(h.destination());
        else vault(h.destination());
        if (!matches(h.destination(), h))throw new IOException("Moved file is missing or changed: "+h.destination());
        Path dest=available(h.source(), Set.of());
        managed(dest);
        /* Record restore intent before the reverse move; ambiguous interruption requires inspection. */
        store.write(status(h, "RESTORE_PENDING", "Restoring to "+dest));
        try {
            Files.createDirectories(dest.getParent());
            managed(dest);
            if (h.kind()==Kind.MOVE)managed(h.destination());
            else vault(h.destination());
            Files.move(h.destination(), dest);
            store.write(status(h, "UNDONE", "Restored to "+dest));
        } catch (IOException e) {
            if (Files.exists(h.destination(), NOFOLLOW_LINKS)&&Files.notExists(dest, NOFOLLOW_LINKS))store.write(status(h, "DONE", "Restore failed: "+e.getMessage()));
            else store.write(status(h, "ATTENTION", "Restore interrupted; inspect "+dest));
            throw e;
        }
        scanned=false;
        issued.clear();
    }

    // Restore one existing quarantine record through the shared reversal method.
    public synchronized void restore(String id)throws IOException {
        History h=find(id);
        if (h.kind()!=Kind.QUARANTINE)throw new IOException("Not quarantined");
        reverse(h);
    }
    /** Restore an explicitly selected set, independently reporting any blocked files. */
    // Bulk restoration accepts stable history IDs, deduplicates them, and reuses restore()
    // for each file. An IOException for one file is reported without blocking other IDs.
    public synchronized Result restoreSelected(Collection<String> ids, Consumer<String> progress) {
        int count=0;
        List<String> errors=new ArrayList<>();
        /* Copy the requested IDs and process each unique ID once, preserving selection order. */
        for (String id:new LinkedHashSet<>(List.copyOf(ids))) {
            History h=store.history.get(id);
            String label=h==null?id:h.source().toString();
            try {
                progress.accept("Restoring "+label);
                restore(id);
                count++;
            }
            catch (IOException e) {
                errors.add(label+": "+e.getMessage());
            }
        }
        return new Result("restore", count, errors);
    }

    // Undo remaining DONE actions in a batch in reverse journal order. Reuse reverse()
    // for both moves and quarantine, collecting failures without discarding completed work.
    public synchronized Result undo(String batch, Consumer<String> progress)throws IOException {
        if (batch==null||batch.isBlank())batch=history().stream().filter(h->h.status().equals("DONE")).map(History::batch).findFirst().orElseThrow(()->new IOException("Nothing to undo"));
        int count=0;
        List<String> errors=new ArrayList<>();
        List<History> rows=new ArrayList<>(store.history.values());
        Collections.reverse(rows);
        for (History h:rows) {
            if (!h.batch().equals(batch)||!h.status().equals("DONE"))continue;
            try {
                progress.accept("Undoing "+h.source());
                reverse(h);
                count++;
            } catch (IOException e) {
                errors.add(h.source()+": "+e.getMessage());
            }
        }
        return new Result(batch, count, errors);
    }

    // Permanent removal is limited to a valid quarantined file with explicit confirmation
    // (or enabled retention). Verify content, journal intent, delete and record ERASED.
    public synchronized void erase(String id, boolean confirmed)throws IOException {
        if (!confirmed)throw new IOException("Permanent erasure needs explicit confirmation");
        History h=find(id);
        if (h.kind()!=Kind.QUARANTINE)throw new IOException("Not quarantined");
        vault(h.destination());
        if (!matches(h.destination(), h))throw new IOException("Quarantine file changed; erase refused");
        store.write(status(h, "ERASE_PENDING", "Permanent erase approved"));
        try {
            Files.delete(h.destination());
            store.write(status(h, "ERASED", "Permanently erased"));
        } catch (IOException e) {
            if (Files.exists(h.destination(), NOFOLLOW_LINKS))store.write(status(h, "DONE", "Erase failed: "+e.getMessage()));
            throw e;
        }
    }

    // Only when autoErase is enabled, erase quarantined files older than the configured cutoff.
    // The default setting is off; record per-file errors.
    public synchronized List<String> retention()throws IOException {
        List<String> errors=new ArrayList<>();
        if (settings.autoErase()) {
            long cutoff=Instant.now().minus(Duration.ofDays(settings.retentionDays())).toEpochMilli();
            for (var h:quarantine())if (h.time()<cutoff)try {
                erase(h.id(), true);
            } catch (IOException e) {
                errors.add(e.getMessage());
            }
        }
        return errors;
    }

    // Run opt-in category moves for selected registered roots. Rescan each root and generate
    // a fresh move-only plan; automatic tidying never proposes quarantine.
    public synchronized List<Result> automate(Consumer<String> progress)throws IOException {
        List<Result> out=new ArrayList<>();
        if (!settings.automatic())return out;
        for (Path p:settings.autoFolders()) {
            if (!roots.contains(p))continue;
            scan(progress);
            Plan plan=organize(p, 0, false, false, true, progress);
            if (!plan.changes().isEmpty())out.add(apply(plan, java.util.stream.IntStream.range(0, plan.changes().size()).boxed().toList(), progress));
        }
        return out;
    }

    // M4 - Implement AutoCloseable.close so try-with-resources can release the path helper
    // and persistence lock through a common interface.
    @Override public synchronized void close()throws IOException {
        safety.close();
        store.close();
    }
}
