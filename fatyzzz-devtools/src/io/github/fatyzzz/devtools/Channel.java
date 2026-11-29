package io.github.fatyzzz.devtools;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The file command channel, without Bitwig: reads new lines of dir/cmd.jsonl, hands each {id, op, args} to the
 * handler, appends {id, ok, result | error, ms} to dir/out.jsonl. Does nothing unless dir/enabled exists and dir,
 * enabled and cmd.jsonl belong to the user Bitwig runs as. Lines written while disabled are skipped, never replayed.
 */
public final class Channel {
    public interface Handler { Object handle(String op, Map<String, Object> args) throws Exception; }

    final Path dir, cmd, out, enabled;
    private final Handler handler;
    private long offset = -1;

    public Channel(Path dir, Handler handler) {
        this.dir = dir;
        this.cmd = dir.resolve("cmd.jsonl");
        this.out = dir.resolve("out.jsonl");
        this.enabled = dir.resolve("enabled");
        this.handler = handler;
    }

    /** One poll: runs every complete new command line, in order. Returns how many ran. */
    public int poll() throws IOException {
        long size = Files.isRegularFile(cmd, LinkOption.NOFOLLOW_LINKS) ? Files.size(cmd) : 0;
        if (offset < 0 || !enabled()) { offset = size; return 0; } // first look or disabled: skip what is there
        if (size < offset) offset = 0; // truncated by the client
        if (size == offset) return 0;
        byte[] buf;
        try (RandomAccessFile f = new RandomAccessFile(cmd.toFile(), "r")) {
            f.seek(offset);
            buf = new byte[(int) Math.min(size - offset, 1 << 20)];
            f.readFully(buf);
        }
        int end = -1;
        for (int k = buf.length - 1; k >= 0; k--) if (buf[k] == '\n') { end = k; break; }
        if (end < 0) return 0; // no complete line yet
        offset += end + 1;
        int n = 0;
        for (String line : new String(buf, 0, end, StandardCharsets.UTF_8).split("\n")) {
            if (line.isBlank()) continue;
            append(run(line));
            n++;
        }
        return n;
    }

    boolean enabled() {
        try {
            String me = System.getProperty("user.name");
            for (Path p : new Path[] {dir, enabled})
                if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS) || !Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).getName().equals(me))
                    return false;
            // cmd.jsonl and out.jsonl, when there: plain files of ours, never symlinks to somewhere else
            for (Path p : new Path[] {cmd, out})
                if (Files.exists(p, LinkOption.NOFOLLOW_LINKS) && (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
                        || !Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).getName().equals(me)))
                    return false;
            return Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> run(String line) {
        Map<String, Object> r = new LinkedHashMap<>();
        long t0 = System.nanoTime();
        try {
            Object req = Json.parse(line);
            if (!(req instanceof Map)) throw new IllegalArgumentException("a command is a JSON object {id, op, args}");
            Map<String, Object> m = (Map<String, Object>) req;
            r.put("id", m.get("id"));
            Object op = m.get("op"), args = m.get("args");
            if (!(op instanceof String)) throw new IllegalArgumentException("op must be a string");
            if (args != null && !(args instanceof Map)) throw new IllegalArgumentException("args must be an object");
            Object res = handler.handle((String) op, args == null ? new LinkedHashMap<>() : (Map<String, Object>) args);
            r.put("ok", true);
            r.put("result", res);
        } catch (Throwable e) {
            r.putIfAbsent("id", null);
            r.put("ok", false);
            r.put("error", e.getMessage() != null ? e.getClass().getSimpleName() + ": " + e.getMessage() : e.toString());
        }
        r.put("ms", (System.nanoTime() - t0) / 1_000_000);
        return r;
    }

    private void append(Map<String, Object> r) throws IOException {
        Files.writeString(out, Json.write(r) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }
}
