package org.oganai.core;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.oganai.core.Model.*;
/** Local, forced append-only journal and atomically replaced preferences. */
// M1/M2 - Package-private persistence collaborator, not a database server. It owns the
// settings file, action journal and session lock; the service mediates public access.
// This version uses Java Properties and TSV, not SQLite.
final class Store implements AutoCloseable {
    // Paths and in-memory data. These are package-private, so encapsulation is at package/service level.
    final Path data, quarantine, log;
    final Properties prefs=new Properties();
    final Map<String, History> history=new LinkedHashMap<>();

    // Private resources for checking journal paths and excluding simultaneous sessions.
    private final Safety guard;
    private final FileChannel lockChannel;
    private final FileLock lock;

    // Create and inspect storage directories, acquire an exclusive lock, and load saved state.
    // Replay journal entries so the latest state for each action ID is available. Refuse a damaged journal.
    Store(Path data) throws IOException {
        this.data=Safety.abs(data);
        quarantine=this.data.resolve("quarantine");
        log=this.data.resolve("logs/activity.tsv");
        try(Safety s=new Safety(this.data)) {
            s.chain(this.data);
            Files.createDirectories(this.data);
            s.chain(this.data);
            s.chain(quarantine);
            s.chain(log.getParent());
            Files.createDirectories(quarantine);
            Files.createDirectories(log.getParent());
            s.chain(this.data.resolve("session.lock"));
            s.chain(this.data.resolve("settings.properties"));
            s.chain(log);
        }
        /* Acquire a process-level lock before reading or changing shared state. */
        lockChannel=FileChannel.open(this.data.resolve("session.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock l;
        try {
            l=lockChannel.tryLock();
        } catch (OverlappingFileLockException e) {
            l=null;
        }
        if (l==null) {
            lockChannel.close();
            throw new IOException("Oganai is already running. Close the other app or CLI first.");
        }
        lock=l;
        guard=new Safety(this.data);
        try {
            Path p=this.data.resolve("settings.properties");
            if (Files.exists(p))try(var in=Files.newInputStream(p)) {
                prefs.load(in);
            }
            if (Files.exists(log)) {
                int line=0;
                for (String s:Files.readAllLines(log, StandardCharsets.UTF_8)) {
                    line++;
                    if (s.isBlank())continue;
                    try {
                        var h=decode(s);
                        /* The most recent journal line for an action represents its current state. */
                        history.put(h.id(), h);
                    } catch (RuntimeException ex) {
                        throw new IOException("Activity journal is damaged at line "+line+". No changes allowed; preserve your Oganai data.", ex);
                    }
                }
            }
        } catch (IOException|RuntimeException ex) {
            close();
            throw ex;
        }
    }

    // Encode paths/messages so tabs or newlines cannot break the journal format. This is not encryption.
    static String enc(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    // Decode the URL-safe Base64 text into the original UTF-8 string.
    static String dec(String s) {
        return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
    }

    // Serialize a History record into ten tab-separated fields.
    static String encode(History h) {
        return String.join("\t", h.id(), h.batch(), h.kind().name(), enc(h.source().toString()), enc(h.destination().toString()), h.hash(), Long.toString(h.size()), Long.toString(h.time()), h.status(), enc(h.message()));
    }

    // Validate the field count and reconstruct the history value; invalid types cause load failure.
    static History decode(String s) {
        String[] a=s.split("\t", -1);
        if (a.length!=10)throw new IllegalArgumentException("journal");
        return new History(a[0], a[1], Kind.valueOf(a[2]), Path.of(dec(a[3])), Path.of(dec(a[4])), a[5], Long.parseLong(a[6]), Long.parseLong(a[7]), a[8], dec(a[9]));
    }

    // M5 - Append the new action state and force it to storage before updating the in-memory map.
    // Earlier records remain available in the journal for audit.
    void write(History h)throws IOException {
        byte[] bytes=(encode(h)+"\n").getBytes(StandardCharsets.UTF_8);
        guard.chain(log);
        try(var f=FileChannel.open(log, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            var b=java.nio.ByteBuffer.wrap(bytes);
            while (b.hasRemaining())f.write(b);
            f.force(true);
        }
        history.put(h.id(), h);
    }

    // Write preferences to a temporary file, sync it, then replace the old settings file.
    // Use an atomic move when supported and clean up the temporary file.
    void save()throws IOException {
        Path p=data.resolve("settings.properties");
        guard.chain(p);
        Path tmp=Files.createTempFile(data, "settings-", ".tmp");
        try {
            try(var f=new FileOutputStream(tmp.toFile())) {
                prefs.store(f, "Oganai settings");
                f.getFD().sync();
            }
            try {
                Files.move(tmp, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    // Read a comma-separated set of encoded paths from preferences.
    Set<Path> paths(String name) {
        Set<Path> p=new LinkedHashSet<>();
        for (String x:prefs.getProperty(name, "").split(","))if (!x.isBlank())p.add(Path.of(dec(x)));
        return p;
    }

    // Encode paths before storing the list, preserving commas in actual file names.
    void paths(String name, Collection<Path> paths) {
        prefs.setProperty(name, String.join(",", paths.stream().map(p->enc(p.toString())).toList()));
    }

    // Release the helper and lock, closing the channel even if lock release fails.
    @Override public void close()throws IOException {
        guard.close();
        try {
            lock.release();
        } finally {
            lockChannel.close();
        }
    }
}
