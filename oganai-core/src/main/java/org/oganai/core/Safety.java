package org.oganai.core;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
/** Fail-closed path policy. Never follow links or Windows reparse/recall/offline entries. */
// M2/M5 - Encapsulates path protection behind location(), managed(), chain() and entry().
// The service uses these checks rather than trusting the front-end selection.
public final class Safety implements AutoCloseable {
    // Select the Windows-only file attribute inspection when running on Windows.
    static final boolean WINDOWS=System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

    // Protected directory names, checked case-insensitively in every path component.
    private static final Set<String> BLOCKED=Set.of("windows", "program files", "program files (x86)", "programdata", "appdata", "$recycle.bin", "system volume information", ".git", ".ssh", ".gnupg");

    // The application data directory is outside the user-managed library.
    private final Path data;

    // Reuse a PowerShell helper to query Windows attributes without launching one per file.
    private Process ps;
    private BufferedReader in;
    private BufferedWriter out;

    // Normalize the data path once for subsequent containment checks.
    public Safety(Path data) {
        this.data=abs(data);
    }

    // Normalize relative paths and dot segments into absolute paths.
    public static Path abs(Path p) {
        return p.toAbsolutePath().normalize();
    }

    // Compare whole path components, not textual prefixes, for containment.
    private static boolean within(Path a, Path b) {
        return abs(a).startsWith(abs(b));
    }

    // Reject drive roots, app data (including ancestors), blocked directory names and custom protections.
    public void location(Path p, Collection<Path> protectedPaths) throws IOException {
        p=abs(p);
        if (p.getParent()==null) throw new IOException("Drive roots are protected: "+p);
        if (within(p, data)||within(data, p)) throw new IOException("Oganai data is protected: "+p);
        for (Path part:p) if (BLOCKED.contains(part.toString().toLowerCase(Locale.ROOT))) throw new IOException("Protected path: "+p);
        for (Path x:protectedPaths) if (within(p, x)) throw new IOException("User-protected path: "+p);
    }

    // Require both an allowed location and membership in a registered root; inspect its path chain.
    public void managed(Path p, Collection<Path> roots, Collection<Path> protectedPaths) throws IOException {
        p=abs(p);
        location(p, protectedPaths);
        boolean ok=false;
        for (Path root:roots) if (within(p, root)) {
            ok=true;
            break;
        }
        if (!ok) throw new IOException("Outside registered folders: "+p);
        chain(p);
    }

    // Check existing components from the filesystem root downwards. Reject links, redirects
    // and uninspectable paths before reading or moving content.
    public void chain(Path p) throws IOException {
        p=abs(p);
        Path cur=p.getRoot();
        for (Path part:p) {
            cur=cur.resolve(part);
            if (!Files.exists(cur, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.notExists(cur, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Cannot inspect: "+cur);
                continue;
            }
            entry(cur);
            Path real=cur.toRealPath();
            if (!real.equals(cur)) throw new IOException("Redirected path: "+cur);
        }
    }

    // Read attributes without following links. On Windows reject reparse, offline and recall flags
    // to avoid junction traversal and fetching cloud-only files.
    public void entry(Path p) throws IOException {
        var a=Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (a.isSymbolicLink()||a.isOther()||(!a.isDirectory()&&!a.isRegularFile())) throw new IOException("Link or special file: "+p);
        if (WINDOWS) {
            long flags=winAttributes(p);
            if ((flags & (0x400L|0x1000L|0x40000L|0x400000L))!=0) throw new IOException("Reparse, offline or recall entry: "+p);
        }
    }

    // Ask the Windows helper for numeric attributes. Base64 transports paths as data rather than
    // PowerShell commands; unreadable or invalid responses are treated as errors.
    private synchronized long winAttributes(Path p) throws IOException {
        try {
            if (ps==null||!ps.isAlive()) {
                String script="$ErrorActionPreference='Stop'; while (($line=[Console]::ReadLine()) -ne $null) { try { $p=[Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($line)); [Console]::WriteLine([long][IO.File]::GetAttributes($p)) } catch { [Console]::WriteLine('ERROR') } }";
                String encoded=Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_16LE));
                ps=new ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-EncodedCommand", encoded).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                in=ps.inputReader(StandardCharsets.US_ASCII);
                out=ps.outputWriter(StandardCharsets.US_ASCII);
            }
            out.write(Base64.getEncoder().encodeToString(p.toString().getBytes(StandardCharsets.UTF_8)));
            out.newLine();
            out.flush();
            String s=in.readLine();
            if (s==null||s.equals("ERROR")) throw new IOException("Windows attributes unavailable: "+p);
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            throw new IOException("Invalid Windows attribute response", e);
        }
    }

    // Release the external Windows attribute helper if it was started.
    @Override public void close() {
        if (ps!=null)ps.destroy();
    }
}
