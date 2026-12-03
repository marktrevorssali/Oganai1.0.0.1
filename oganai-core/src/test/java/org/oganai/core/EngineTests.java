package org.oganai.core;
import static org.oganai.core.Model.*;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.io.*;

// M5 - Executable regression suite for the file-management engine. Uses isolated temporary
// folders instead of the user library, checking both valid operations and rejected actions.
public final class EngineTests {
    // Count completed tests; use a no-op progress consumer.
    static int pass;
    static final java.util.function.Consumer<String> Q=s-> {
    };

    // M4 - Functional interface for different test lambdas, all executed through run().
    interface Test {
        void run()throws Exception;
    }

    // Run the test and count it only if no assertion or exception fails.
    static void test(String name, Test t)throws Exception {
        t.run();
        pass++;
        System.out.println("PASS  "+name);
    }

    // Throw AssertionError when an expected condition is false.
    static void check(boolean b, String m) {
        if (!b)throw new AssertionError(m);
    }

    // A negative test must throw IOException; unexpected success fails the test.
    static void refused(Test t)throws Exception {
        try {
            t.run();
            throw new AssertionError("Expected refusal");
        } catch (IOException expected) {
        }
    }

    // Reusable fixture owns a temporary library, isolated state and service.
    // Windows uses a home-directory fixture because AppData is protected. AutoCloseable
    // allows deterministic cleanup and service restart tests without touching real user files.
    static class Env implements AutoCloseable {
        Path base, root, data;
        OganaiService s;
        Env()throws Exception {
            base=Safety.WINDOWS?Files.createTempDirectory(Path.of(System.getProperty("user.home")), "oganai-test-"):Files.createTempDirectory("oganai-test-");
            root=Files.createDirectory(base.resolve("library"));
            data=base.resolve("state");
            s=new OganaiService(data);
            s.addFolder(root);
        }
        Path file(String name, String contents)throws Exception {
            Path p=root.resolve(name);
            Files.createDirectories(p.getParent());
            return Files.writeString(p, contents);
        }
        Plan organize()throws Exception {
            s.scan(Q);
            return s.organize(root, 0, false, false, false, Q);
        }
        Result apply(Plan p)throws Exception {
            return s.apply(p, java.util.stream.IntStream.range(0, p.changes().size()).boxed().toList(), Q);
        }
        void reopen()throws Exception {
            s.close();
            s=new OganaiService(data);
        }
        public void close()throws Exception {
            s.close();
            try(var paths=Files.walk(base)) {
                for (Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }

    // Run all engine regression scenarios in sequence. A failing assertion stops the suite.
    public static void main(String[] args)throws Exception {
        // M5 regression: categories and default settings.
        test("categories and default settings", ()-> {
            try(var e=new Env()) {
                check(category(Path.of("PHOTO.JPG")).equals("Images"), "category");
                check(category(Path.of("archive.zip")).equals("Archives"), "archive");
                check(e.s.settings().retentionDays()==30&&!e.s.settings().automatic()&&!e.s.settings().autoErase(), "defaults");
            }
        });

        // M5 regression: scan is read-only; blocks protected paths and external paths.
        test("scan is read-only; blocks protected paths and external paths", ()-> {
            try(var e=new Env()) {
                Path p=e.file("visible.txt", "x");
                e.file(".git/secret.txt", "secret");
                e.file(".ssh/key", "secret");
                e.file("Windows/system.txt", "secret");
                Path external=Files.writeString(e.base.resolve("outside.txt"), "outside");
                var s=e.s.scan(Q);
                check(s.files().size()==1&&s.files().getFirst().path().equals(p), "protected scan");
                check(Files.exists(external)&&Files.exists(p), "read only");
                refused(()->e.s.addFolder(e.root.getRoot()));
                refused(()->e.s.addFolder(e.data));
            }
        });

        // M5 regression: symlink and directory redirect skipped.
        test("symlink and directory redirect skipped", ()-> {
            try(var e=new Env()) {
                Path outside=Files.createDirectory(e.base.resolve("outside"));
                Files.writeString(outside.resolve("secret.txt"), "private");
                try {
                    Files.createSymbolicLink(e.root.resolve("link"), outside);
                } catch (UnsupportedOperationException|IOException ex) {
                    System.out.println("  Link creation unavailable on host; test conditional.");
                    return;
                }
                e.file("normal.txt", "x");
                check(e.s.scan(Q).files().size()==1, "link followed");
            }
        });

        // M5 regression: exact duplicates, keeper selection, selective apply, restart and restore.
        test("exact duplicates, keeper selection, selective apply, restart and restore", ()-> {
            try(var e=new Env()) {
                Path a1=e.file("a.txt", "abc"), b=e.file("b.txt", "abc"), c=e.file("c.txt", "abc"), d=e.file("d.txt", "xyz");
                Files.setLastModifiedTime(a1, FileTime.fromMillis(1000000000000L));
                e.s.scan(Q);
                var g=e.s.duplicates(Q);
                check(g.size()==1&&g.getFirst().files().size()==3, "exact dupes");
                var p=e.s.duplicatePlan(g, Map.of(g.getFirst().hash(), b), Keep.OLDEST);
                check(p.changes().size()==2&&Files.exists(a1), "preview");
                var r=e.s.apply(p, List.of(0), Q);
                check(r.succeeded()==1&&Files.exists(b)&&Files.exists(d), "selected only");
                check(Files.exists(a1)!=Files.exists(c), "one removed");
                e.reopen();
                check(e.s.quarantine().size()==1, "persist quarantine");
                e.s.restore(e.s.quarantine().getFirst().id());
                check(Files.exists(a1)&&Files.exists(b)&&Files.exists(c), "restore");
            }
        });

        // M5 regression: full hash catches equal size and matching beginning/end.
        test("full hash catches equal size and matching beginning/end", ()-> {
            try(var e=new Env()) {
                byte[] x=new byte[200000], y=x.clone();
                y[100000]=1;
                Files.write(e.root.resolve("a.bin"), x);
                Files.write(e.root.resolve("b.bin"), y);
                e.s.scan(Q);
                check(e.s.duplicates(Q).isEmpty(), "partial false positive");
            }
        });

        // M5 regression: keeper modified after preview blocks removal.
        test("keeper modified after preview blocks removal", ()-> {
            try(var e=new Env()) {
                Path a1=e.file("a.txt", "abc"), b=e.file("b.txt", "abc");
                e.s.scan(Q);
                var g=e.s.duplicates(Q);
                var p=e.s.duplicatePlan(g, Map.of(g.getFirst().hash(), a1), Keep.OLDEST);
                FileTime old=Files.getLastModifiedTime(a1);
                Files.writeString(a1, "xyz");
                Files.setLastModifiedTime(a1, old);
                var r=e.apply(p);
                check(r.succeeded()==0&&Files.exists(b), "stale keeper");
            }
        });

        // M5 regression: category collision, selective move, undo collision.
        test("category collision, selective move, undo collision", ()-> {
            try(var e=new Env()) {
                Path p=e.file("report.pdf", "new"), existing=e.file("Documents/report.pdf", "old"), other=e.file("photo.jpg", "image");
                var plan=e.organize();
                check(plan.changes().size()==2, "plan size");
                int i=0;
                while (!plan.changes().get(i).source().path().equals(p))i++;
                check(plan.changes().get(i).destination().endsWith("report (1).pdf"), "collision suffix");
                var r=e.s.apply(plan, List.of(i), Q);
                check(r.succeeded()==1&&!Files.exists(p)&&Files.exists(other)&&Files.readString(existing).equals("old"), "move");
                e.file("report.pdf", "replacement");
                e.reopen();
                var u=e.s.undo(r.batch(), Q);
                check(u.succeeded()==1&&Files.readString(p).equals("replacement")&&Files.readString(e.root.resolve("report (1).pdf")).equals("new"), "collision restore");
            }
        });

        // M5 regression: late destination collision refuses overwrite.
        test("late destination collision refuses overwrite", ()-> {
            try(var e=new Env()) {
                Path p=e.file("a.txt", "original");
                Plan plan=e.organize();
                Path dest=plan.changes().getFirst().destination();
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, "new occupant");
                check(e.apply(plan).succeeded()==0&&Files.readString(dest).equals("new occupant")&&Files.exists(p), "late collision");
            }
        });

        // M5 regression: stale source with same size/time is refused.
        test("stale source with same size/time is refused", ()-> {
            try(var e=new Env()) {
                Path p=e.file("a.txt", "abc");
                Plan plan=e.organize();
                var time=Files.getLastModifiedTime(p);
                Files.writeString(p, "xyz");
                Files.setLastModifiedTime(p, time);
                check(e.apply(plan).succeeded()==0&&Files.readString(p).equals("xyz"), "changed content");
            }
        });

        // M5 regression: custom protection blocks destination and scan.
        test("custom protection blocks destination and scan", ()-> {
            try(var e=new Env()) {
                e.file("secret/a.txt", "x");
                e.file("a.txt", "a");
                var s=e.s.settings();
                e.s.saveSettings(new Settings(false, 30, false, false, 60, Set.of(), Set.of(e.root.resolve("secret"), e.root.resolve("Documents"))));
                check(e.s.scan(Q).files().size()==1, "custom protected scan");
                check(e.s.organize(e.root, 0, false, false, false, Q).changes().isEmpty(), "destination policy");
            }
        });

        // M5 regression: permanent erasure requires confirmation; no retention by default.
        test("permanent erasure requires confirmation; no retention by default", ()-> {
            try(var e=new Env()) {
                e.file("empty.txt", "");
                e.s.scan(Q);
                var p=e.s.organize(e.root, 0, true, false, false, Q);
                check(e.apply(p).succeeded()==1, "quarantine empty");
                var h=e.s.quarantine().getFirst();
                refused(()->e.s.erase(h.id(), false));
                e.s.retention();
                check(Files.exists(h.destination()), "retention disabled");
                e.s.erase(h.id(), true);
                check(!Files.exists(h.destination())&&e.s.quarantine().isEmpty(), "erase");
            }
        });

        // M5 regression: automatic tidying moves only top-level files, never quarantines.
        test("automatic tidying moves only top-level files, never quarantines", ()-> {
            try(var e=new Env()) {
                Path p=e.file("setup.exe", "installer");
                Files.setLastModifiedTime(p, FileTime.fromMillis(1000000000000L));
                e.file("empty.txt", "");
                e.file("sub/nested.txt", "x");
                e.s.saveSettings(new Settings(false, 30, false, true, 1, Set.of(e.root), Set.of()));
                var r=e.s.automate(Q);
                check(r.stream().mapToInt(Result::succeeded).sum()==2&&e.s.quarantine().isEmpty(), "automation");
                check(Files.exists(e.root.resolve("Installers/setup.exe"))&&Files.exists(e.root.resolve("Documents/empty.txt"))&&Files.exists(e.root.resolve("sub/nested.txt")), "automation moves");
            }
        });

        // M5 regression: concurrent session lock.
        test("concurrent session lock", ()-> {
            try(var e=new Env()) {
                refused(()-> {
                    try(var another=new OganaiService(e.data)) {
                    };
                });
            }
        });

        // M5 regression: unissued or stale plans are refused.
        test("unissued or stale plans are refused", ()-> {
            try(var e=new Env()) {
                e.file("a.txt", "x");
                var p=e.organize();
                refused(()->e.s.apply(new Plan(p.title(), p.changes()), List.of(0), Q));
                e.s.scan(Q);
                refused(()->e.s.apply(p, List.of(0), Q));
            }
        });

        // M5 regression: interrupted move journal recovered on startup.
        test("interrupted move journal recovered on startup", ()-> {
            try(var e=new Env()) {
                Path p=e.file("a.txt", "abc");
                var plan=e.organize();
                var c=plan.changes().getFirst();
                Path dest=c.destination();
                e.s.close();
                try(var store=new Store(e.data)) {
                    store.write(new History("test-pending", "batch", Kind.MOVE, p, dest, c.hash(), c.source().size(), System.currentTimeMillis(), "PENDING", "test"));
                    Files.createDirectories(dest.getParent());
                    Files.move(p, dest);
                }
                e.s=new OganaiService(e.data);
                check(e.s.history().getFirst().status().equals("DONE"), "recovery");
                check(e.s.undo("batch", Q).succeeded()==1&&Files.exists(p), "recovery undo");
            }
        });

        // M5 regression: bulk restore all across batches, with collision and persistent journal.
        test("bulk restore all across batches, with collision and persistent journal", ()-> {
            try(var e=new Env()) {
                Path a=e.file("a.txt", ""), b=e.file("b.txt", "");
                e.s.scan(Q);
                check(e.apply(e.s.organize(e.root, 0, true, false, false, Q)).succeeded()==2, "first quarantine");
                Path c=e.file("c.txt", "");
                e.s.scan(Q);
                check(e.apply(e.s.organize(e.root, 0, true, false, false, Q)).succeeded()==1, "second quarantine");
                e.file("a.txt", "replacement");
                var ids=e.s.quarantine().stream().map(History::id).toList();
                var selected=new ArrayList<>(ids);
                selected.add(ids.getFirst());
                var r=e.s.restoreSelected(selected, Q);
                check(r.succeeded()==3&&r.failures().isEmpty(), "all restored once");
                check(Files.readString(a).equals("replacement")&&Files.exists(e.root.resolve("a (1).txt"))&&Files.exists(b)&&Files.exists(c), "collision safe");
                e.reopen();
                check(e.s.quarantine().isEmpty()&&e.s.history().stream().allMatch(h->h.status().equals("UNDONE")), "journal persistence");
            }
        });

        // M5 regression: bulk restore skips blocked entries and continues; selected only.
        test("bulk restore skips blocked entries and continues; selected only", ()-> {
            try(var e=new Env()) {
                e.file("a.txt", "");
                e.file("b.txt", "");
                e.file("c.txt", "");
                e.s.scan(Q);
                e.apply(e.s.organize(e.root, 0, true, false, false, Q));
                var rows=e.s.quarantine();
                var a=rows.stream().filter(h->h.source().endsWith("a.txt")).findFirst().orElseThrow();
                var b=rows.stream().filter(h->h.source().endsWith("b.txt")).findFirst().orElseThrow();
                e.s.saveSettings(new Settings(false, 30, false, false, 60, Set.of(), Set.of(a.source())));
                var r=e.s.restoreSelected(List.of(a.id(), b.id(), "missing-id"), Q);
                check(r.succeeded()==1&&r.failures().size()==2, "partial results");
                check(Files.exists(b.source())&&!Files.exists(a.source())&&e.s.quarantine().size()==2, "blocked and unselected retained");
            }
        });
        System.out.println("\n"+pass+" tests passed.");
    }
}
