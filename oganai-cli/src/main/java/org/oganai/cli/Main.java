package org.oganai.cli;
import org.oganai.core.*;
import static org.oganai.core.Model.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

// CLI entry point. It translates command-line arguments into the same service operations
// used by the GUI; there is no separate file mutation implementation.
public final class Main {
    // M4 - A Consumer implementation that ignores progress messages for concise terminal output.
    static final Consumer<String> QUIET=s-> {
    };

    // Display help or open a service using try-with-resources; report failures with a nonzero exit.
    public static void main(String[] args) {
        try {
            if (args.length==0||List.of(args).contains("--help")) {
                help();
                return;
            }
            try(var s=new OganaiService(OganaiService.defaultData())) {
                run(s, List.of(args));
            }
        } catch (Exception e) {
            System.err.println("Oganai: "+e.getMessage());
            System.exit(1);
        }
    }

    // Print the available commands and remind the user that file changes need --apply.
    static void help() {
        System.out.println("Oganai 1.0.0\n  library add|remove <folder>; library list\n  scan; overview; dupes [--keep oldest|newest|shortest] [--apply]\n  organize <folder> [--recursive] [--installers-older-than 60] [--empty-files] [--apply]\n  quarantine; restore <id> --apply; erase <id> --apply --confirm-erase\n  activity; undo [batch-id] [--apply]; retention --apply\nWithout --apply, file changes are only previewed. Library add/remove update settings only.");
    }

    // Return a flag value or default; reject a flag that is missing its required value.
    static String value(List<String>a, String flag, String d) {
        int i=a.indexOf(flag);
        if (i<0)return d;
        if (i+1>=a.size()||a.get(i+1).startsWith("--"))throw new IllegalArgumentException("Missing value for "+flag);
        return a.get(i+1);
    }

    // Validate a positional command argument before using it.
    static String at(List<String>a, int i) {
        if (i>=a.size()||a.get(i).startsWith("--"))throw new IllegalArgumentException("Missing argument; use --help");
        return a.get(i);
    }

    // Display the action result and send individual errors to standard error.
    static void show(Result r) {
        System.out.println("Batch "+r.batch()+": "+r.succeeded()+" succeeded, "+r.failures().size()+" failed");
        r.failures().forEach(System.err::println);
    }

    // Run a read-only scan and report count, total size and skipped entries.
    static void scan(OganaiService s) {
        Scan scan=s.scan(QUIET);
        System.out.println(scan.files().size()+" files; "+bytes(scan.files().stream().mapToLong(FileInfo::size).sum())+"; "+scan.warnings().size()+" warnings");
        scan.warnings().forEach(w->System.err.println("Skipped: "+w));
    }

    // Print the complete preview before applying; without --apply, do not move files.
    static void plan(OganaiService s, Plan p, boolean apply)throws Exception {
        System.out.println(p.title()+" — "+p.changes().size()+" proposed changes");
        for (int i=0; i<p.changes().size(); i++) {
            var c=p.changes().get(i);
            System.out.println((i+1)+". "+c.kind()+" "+c.source().path()+" -> "+(c.destination()==null?"Quarantine":c.destination())+" ["+c.reason()+"]");
        }
        if (apply)show(s.apply(p, java.util.stream.IntStream.range(0, p.changes().size()).boxed().toList(), QUIET));
        else System.out.println("Dry run. No files changed. Add --apply to execute.");
    }

    // Print journal entries with their stable action IDs, batch IDs and states.
    static void history(List<History> rows) {
        for (var h:rows)System.out.println(h.id()+" | batch "+h.batch()+" | "+h.status()+" | "+h.source()+" -> "+h.destination()+" | "+h.message());
        if (rows.isEmpty())System.out.println("No entries.");
    }

    // Dispatch user commands to the service. File-changing commands require --apply;
    // permanent erasure additionally requires --confirm-erase.
    static void run(OganaiService s, List<String>a)throws Exception {
        boolean apply=a.contains("--apply");
        switch (a.getFirst()) {
            case "library"-> {
                switch (at(a, 1)) {
                    case "add"-> {
                        s.addFolder(Path.of(at(a, 2)));
                        System.out.println("Registered folder (no files changed)");
                    }
                    case "remove"-> {
                        s.removeFolder(Path.of(at(a, 2)));
                        System.out.println("Unregistered folder (no files changed)");
                    }
                    case "list"->s.roots().forEach(System.out::println);
                    default->help();
                }
            }
            case "scan"->scan(s);
            case "overview"-> {
                scan(s);
                Map<String, Long> sizes=new TreeMap<>();
                for (var f:s.latest().files())sizes.merge(category(f.path()), f.size(), Long::sum);
                sizes.forEach((k, v)->System.out.println(k+": "+bytes(v)));
                System.out.println("Quarantine: "+s.quarantine().size()+" files; data: "+s.data());
            }
            case "dupes"-> {
                scan(s);
                Keep keep=switch (value(a, "--keep", "oldest")) {
                    case "oldest"->Keep.OLDEST;
                    case "newest"->Keep.NEWEST;
                    case "shortest", "shortest-path"->Keep.SHORTEST_PATH;
                    default->throw new IllegalArgumentException("Unknown keep strategy");
                };
                var groups=s.duplicates(QUIET);
                plan(s, s.duplicatePlan(groups, Map.of(), keep), apply);
            }
            case "organize"-> {
                scan(s);
                plan(s, s.organize(Path.of(at(a, 1)), Integer.parseInt(value(a, "--installers-older-than", "0")), a.contains("--empty-files"), a.contains("--recursive"), false, QUIET), apply);
            }
            case "quarantine"->history(s.quarantine());
            case "activity"->history(s.history());
            case "restore"-> {
                String id=at(a, 1);
                if (apply) {
                    s.restore(id);
                    System.out.println("Restored.");
                } else history(s.quarantine().stream().filter(h->h.id().equals(id)).toList());
            }
            case "erase"-> {
                String id=at(a, 1);
                if (apply) {
                    s.erase(id, a.contains("--confirm-erase"));
                    System.out.println("Permanently erased.");
                } else {
                    history(s.quarantine().stream().filter(h->h.id().equals(id)).toList());
                    System.out.println("Permanent action requires --apply --confirm-erase");
                }
            }
            case "undo"-> {
                String batch=a.size()>1&&!a.get(1).startsWith("--")?a.get(1):null;
                if (apply)show(s.undo(batch, QUIET));
                else {
                    String b=batch==null?s.history().stream().filter(h->h.status().equals("DONE")).map(History::batch).findFirst().orElse(""):batch;
                    history(s.history().stream().filter(h->h.batch().equals(b)&&h.status().equals("DONE")).toList());
                    System.out.println("Dry run. Add --apply to undo.");
                }
            }
            case "retention"-> {
                if (apply)s.retention().forEach(System.err::println);
                else System.out.println("Retention: "+s.settings().retentionDays()+" days; automatic erase "+s.settings().autoErase()+". Add --apply to run enabled retention.");
            }
            default->throw new IllegalArgumentException("Unknown command; use --help");
        }
    }
}
