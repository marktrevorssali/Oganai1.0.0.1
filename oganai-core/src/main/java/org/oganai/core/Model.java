package org.oganai.core;
import java.nio.file.Path;
import java.util.*;

// M1 - Domain model. Groups the value objects shared by the engine, CLI and desktop.
// Records give each object named attributes, accessors and value equality; no UI dependency.
public final class Model {
    // Utility holder: do not instantiate Model; instantiate its nested records instead.
    private Model() {
    }

    // M1/M2 - One scanned file: path, byte size, modification time and optional filesystem identity.
    // Record components are final and accessed through generated methods such as path().
    public record FileInfo(Path path, long size, long modified, String key) {
    }

    // One scan aggregates zero or more FileInfo objects and warning messages.
    // List.copyOf prevents callers from changing the stored result through the original lists.
    public record Scan(List<FileInfo> files, List<String> warnings) {
        public Scan {
            files=List.copyOf(files);
            warnings=List.copyOf(warnings);
        }
    }

    // One SHA-256 digest identifies a group of equal-content candidates. The file list is immutable.
    // The detector produces groups of at least two files; the record itself does not enforce this.
    public record DuplicateGroup(String hash, List<FileInfo> files) {
        public DuplicateGroup {
            files=List.copyOf(files);
        }
    }

    // The three supported policies for choosing the duplicate copy to retain.
    public enum Keep {
        OLDEST, NEWEST, SHORTEST_PATH
    }

    // A planned file action is either a category move or a move into quarantine.
    public enum Kind {
        MOVE, QUARANTINE
    }

    // A proposed action refers to one source snapshot, an expected digest, an optional keeper
    // and a destination (null for quarantine). The reason is displayed before applying.
    public record Change(Kind kind, FileInfo source, Path destination, String hash, FileInfo keeper, String reason) {
    }

    // M1/M2 - A plan aggregates zero or more proposed changes. Copying the list protects the
    // reviewed selection from outside mutation; the service also checks plan identity.
    public record Plan(String title, List<Change> changes) {
        public Plan {
            changes=List.copyOf(changes);
        }
    }

    // Reports the batch, number of successful actions and immutable list of failures.
    public record Result(String batch, int succeeded, List<String> failures) {
        public Result {
            failures=List.copyOf(failures);
        }
    }

    // A journal entry connects an action ID and batch ID to file paths, content evidence and state.
    // The service replaces this immutable record when the action changes state.
    public record History(String id, String batch, Kind kind, Path source, Path destination, String hash, long size, long time, String status, String message) {
    }

    // M2 - Compact constructor validates retention and scheduling ranges before accepting settings.
    // Defensive copies of both path sets prevent a caller from silently changing the policy.
    public record Settings(boolean dark, int retentionDays, boolean autoErase, boolean automatic, int intervalMinutes, Set<Path> autoFolders, Set<Path> protectedFolders) {
        public Settings {
            if (retentionDays<1||retentionDays>3650||intervalMinutes<1||intervalMinutes>10080)throw new IllegalArgumentException("Invalid settings range");
            autoFolders=Set.copyOf(autoFolders);
            protectedFolders=Set.copyOf(protectedFolders);
        }
    }

    // Convert a byte count into a readable binary unit for the GUI and CLI.
    public static String bytes(long n) {
        if (n<1024)return n+" B";
        String[] u= {
            "KiB", "MiB", "GiB", "TiB"
        };
        double v=n;
        int i=-1;
        do {
            v/=1024;
            i++;
        }
        while (v>=1024&&i<u.length-1);
        return String.format(Locale.ROOT, "%.1f %s", v, u[i]);
    }

    // Classify by case-insensitive extension; an unknown or missing extension becomes Other.
    public static String category(Path p) {
        String name=p.getFileName().toString().toLowerCase(Locale.ROOT);
        int i=name.lastIndexOf('.');
        String e=i<0?"":name.substring(i+1);
        return switch (e) {
            case "pdf", "doc", "docx", "txt", "rtf", "odt", "xls", "xlsx", "csv", "ppt", "pptx", "odp", "ods", "md", "epub"->"Documents";
            case "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "tif", "tiff", "svg", "raw"->"Images";
            case "mp4", "mkv", "avi", "mov", "wmv", "webm", "m4v"->"Videos";
            case "mp3", "wav", "flac", "aac", "ogg", "m4a"->"Audio";
            case "zip", "rar", "7z", "gz", "tar", "bz2"->"Archives";
            case "exe", "msi", "msix", "appx", "msp"->"Installers";
            case "java", "py", "js", "ts", "html", "css", "json", "xml", "c", "cpp", "cs", "sql"->"Code";
            default->"Other";
        };
    }
}
