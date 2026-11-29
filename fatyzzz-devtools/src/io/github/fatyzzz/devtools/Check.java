package io.github.fatyzzz.devtools;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Argument checks that need no Bitwig classes, so the offline self-test can run them. */
final class Check {
    private Check() {}

    /**
     * Where save_as may write: an absolute, normalised path to a .bwproject file in an existing folder under
     * /tmp/ or ~/Projects/, also after symlinks are followed, and not itself a symlink.
     */
    static Path projectPath(String s, Path home) throws IOException {
        Path p = Path.of(s);
        if (!p.isAbsolute()) throw new IllegalArgumentException("give an absolute path: " + s);
        if (!p.normalize().equals(p)) throw new IllegalArgumentException("no . or .. in the path: " + s);
        String name = p.getFileName() == null ? "" : p.getFileName().toString();
        if (!name.endsWith(".bwproject") || name.length() == ".bwproject".length())
            throw new IllegalArgumentException("give a file name ending in .bwproject: " + s);
        Path tmp = Path.of("/tmp"), projects = home.resolve("Projects");
        if (!inside(p, tmp) && !inside(p, Path.of("/private/tmp")) && !inside(p, projects))
            throw new IllegalArgumentException("only under /tmp/ or ~/Projects/: " + s);
        if (Files.isSymbolicLink(p)) throw new IllegalArgumentException("the file is a symlink: " + s);
        Path dir = p.getParent();
        if (!Files.isDirectory(dir))
            throw new IllegalArgumentException("no folder " + dir);
        Path real = dir.toRealPath();
        if (!insideOrAt(real, tmp.toRealPath()) && !(Files.isDirectory(projects) && insideOrAt(real, projects.toRealPath())))
            throw new IllegalArgumentException("the folder resolves outside /tmp/ and ~/Projects/: " + real);
        return p;
    }

    private static boolean inside(Path p, Path root) { return p.startsWith(root) && !p.equals(root); }

    private static boolean insideOrAt(Path p, Path root) { return p.startsWith(root); }

    /** track=: a whole number is a 0-based index (Integer), anything else a track name (String). */
    static Object trackSelector(String s) {
        String t = s.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("give track=<name or 0-based index>");
        if (t.matches("\\d{1,6}")) return Integer.valueOf(t);
        return t;
    }
}
