package io.github.fatyzzz.devtools;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

/** Offline: JSON round trips, the channel against a fake handler, and argument checks. Run with -ea. Prints DEVTOOLS_SELFTEST_OK. */
public final class DevtoolsSelfTest {
    public static void main(String[] a) throws Exception {
        // JSON
        Object v = Json.parse(" {\"id\":\"a1\",\"op\":\"x\",\"args\":{\"n\":3,\"f\":-1.5e2,\"b\":true,\"z\":null,"
                + "\"l\":[1,\"\\u00e9\\n\\\"\"],\"e\":{}}} ");
        Map<?, ?> m = (Map<?, ?>) v;
        Map<?, ?> args = (Map<?, ?>) m.get("args");
        assert m.get("id").equals("a1");
        assert args.get("n").equals(3L) && args.get("f").equals(-150.0) && args.get("b").equals(true);
        assert args.containsKey("z") && args.get("z") == null;
        assert ((List<?>) args.get("l")).get(1).equals("é\n\"");
        assert Json.parse(Json.write(v)).equals(v) : Json.write(v);
        for (String bad : new String[] {"", "{", "{\"a\":}", "[1,]", "tru", "{\"a\":1} x", "\"\\q\""}) {
            try { Json.parse(bad); assert false : bad; } catch (IllegalArgumentException expected) { }
        }
        assert Json.write("a\u0001").equals("\"a\\u0001\"");

        // channel
        Path d = Files.createTempDirectory("devtools-test");
        Path cmd = d.resolve("cmd.jsonl"), out = d.resolve("out.jsonl");
        Channel ch = new Channel(d, (op, ar) -> {
            if (op.equals("boom")) throw new IllegalStateException("no");
            return Map.of("op", op, "args", ar);
        });
        write(cmd, "{\"id\":\"stale\",\"op\":\"echo\"}\n");
        assert ch.poll() == 0; // first look skips what was there
        write(cmd, "{\"id\":\"off\",\"op\":\"echo\"}\n");
        assert ch.poll() == 0 && !Files.exists(out); // disabled: skipped, never replayed
        Files.createFile(d.resolve("enabled"));
        assert ch.poll() == 0;
        write(cmd, "{\"id\":1,\"op\":\"echo\",\"args\":{\"k\":\"v\"}}\n\nnot json\n{\"id\":\"b\",\"op\":\"boom\"}\n{\"id\":\"part\"");
        assert ch.poll() == 3;
        List<String> lines = Files.readAllLines(out);
        assert lines.size() == 3 : lines;
        Map<?, ?> r0 = (Map<?, ?>) Json.parse(lines.get(0)), r1 = (Map<?, ?>) Json.parse(lines.get(1)),
                r2 = (Map<?, ?>) Json.parse(lines.get(2));
        assert r0.get("id").equals(1L) && r0.get("ok").equals(true) && ((Map<?, ?>) ((Map<?, ?>) r0.get("result")).get("args")).get("k").equals("v");
        assert r1.get("ok").equals(false) && r1.get("id") == null && ((String) r1.get("error")).contains("bad JSON");
        assert r2.get("id").equals("b") && r2.get("error").equals("IllegalStateException: no");
        write(cmd, ",\"op\":\"echo\"}\n"); // the partial line completes
        assert ch.poll() == 1 && Files.readAllLines(out).get(3).contains("\"id\":\"part\"");
        Files.writeString(cmd, "{\"id\":\"t\",\"op\":\"echo\"}\n"); // truncated and rewritten by the client
        assert ch.poll() == 1;
        // out.jsonl swapped for a symlink: the channel switches itself off
        Path elsewhere = Files.createTempFile("devtools-elsewhere", ".txt");
        Files.delete(out);
        Files.createSymbolicLink(out, elsewhere);
        write(cmd, "{\"id\":\"s\",\"op\":\"echo\"}\n");
        assert ch.poll() == 0 && Files.size(elsewhere) == 0;
        Files.delete(out);
        Files.delete(elsewhere);

        // save_as path and notes track checks
        Path home = d.resolve("home");
        Files.createDirectories(home.resolve("Projects/p"));
        Path tmp = Files.createDirectories(Path.of("/tmp/devtools-test-" + ProcessHandle.current().pid()));
        assert Check.projectPath(tmp + "/a.bwproject", home).equals(tmp.resolve("a.bwproject"));
        assert Check.projectPath(home + "/Projects/p/b.bwproject", home) != null;
        Files.createSymbolicLink(home.resolve("Projects/out"), d);
        Files.createSymbolicLink(tmp.resolve("link.bwproject"), d.resolve("x"));
        for (String bad : new String[] {"rel/a.bwproject", tmp + "/../etc/a.bwproject", tmp + "/./a.bwproject",
                tmp + "/a.txt", tmp + "/.bwproject", "/etc/a.bwproject", "/tmp", "/tmpx/a.bwproject",
                home + "/a.bwproject", home + "/Projects/out/c.bwproject", tmp + "/nofolder/a.bwproject",
                tmp + "/link.bwproject"}) {
            try { Check.projectPath(bad, home); assert false : bad; } catch (IllegalArgumentException expected) { }
        }
        assert Check.trackSelector(" 2 ").equals(2) && Check.trackSelector("Bass 2").equals("Bass 2");
        try { Check.trackSelector(" "); assert false; } catch (IllegalArgumentException expected) { }
        System.out.println("DEVTOOLS_SELFTEST_OK " + d);
    }

    private static void write(Path p, String s) throws Exception {
        Files.writeString(p, s, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
