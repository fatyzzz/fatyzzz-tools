package io.github.fatyzzz.devtools;

import bitwig.obf.dom; // one registered action; byf() its id, wGt() its name
import bitwig.obf.drf; // the application; EO() the instance, asyncExec(Runnable) = UI thread, Pp3() every action
import bitwig.obf.PiT; // an arranger/launcher track; ZNA() its clip lane, cc_() its document
import bitwig.obf.lYN; // insert modifiers; lYN.beI = none (a plain drop)
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.This;
import bml.pianoroll.Note;
import bml.pianoroll.PianoRoll;
import bml.pianoroll.Refused;
import com.bitwig.flt.app.agent_debug.JSA; // a command's reply: Gef() the text, beI() what runs after replying
import com.bitwig.flt.app.agent_debug.Pv; // Bitwig's agent-debug command table: beI(name, Map<String,String>) -> JSA
import com.bitwig.flt.app.agent_debug.ijY; // the agent-debug server object the command table hangs off
import com.bitwig.flt.app.gEH; // the application (extends drf); nmA() starts its local command server at launch
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Local command channel for live tests: /tmp/fatyzzz-dev/cmd.jsonl in, out.jsonl out (see Channel, README).
 *
 * Most ops go through Bitwig 6.1.7's own agent-debug command table (com.bitwig.flt.app.agent_debug.Pv), the code
 * behind its built-in "agent-debug" socket server, which is only registered when a launch flag is set. We build that
 * table ourselves, in process, with the application's own bridge (com.bitwig.flt.app.Dr3), and never open a socket.
 * Pv marshals each command to the UI thread itself (asyncExec, 20 s limit), so it is called from our thread.
 */
public final class DevTools {
    private DevTools() {}

    static final String MOD_ID = "fatyzzz-devtools";
    static final Bml.Mod LOG = Bml.mod(MOD_ID);
    static final Path DIR = Path.of("/tmp/fatyzzz-dev");

    private static volatile gEH app;
    private static Pv table;

    @Hook(id = "devtools-start", target = gEH.class, method = "nmA()V", at = At.ENTRY)
    public static void start(@This gEH a) {
        try {
            synchronized (DevTools.class) {
                if (app != null) return;
                app = a;
            }
            Thread t = new Thread(DevTools::loop, "fatyzzz-devtools");
            t.setDaemon(true);
            t.start();
        } catch (Throwable e) {
            LOG.log("devtools did not start", e);
        }
    }

    private static void loop() {
        Channel ch = new Channel(DIR, DevTools::handle);
        boolean said = false;
        while (true) {
            try {
                if (ch.poll() > 0 && !said) { LOG.log("devtools: command channel in use at " + DIR); said = true; }
                Thread.sleep(200);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                LOG.log("devtools poll failed", e);
                try { Thread.sleep(2000); } catch (InterruptedException x) { return; }
            }
        }
    }

    static Object handle(String op, Map<String, Object> args) throws Exception {
        switch (op) {
            case "ping": return Map.of("pong", true, "mod", MOD_ID);
            case "log": LOG.log(str(args, "msg")); return true;
            case "list_actions": return listActions(args.get("filter") == null ? "" : String.valueOf(args.get("filter")));
            case "run_action": return agent("invoke", Map.of("id", str(args, "id")));
            case "open_project": return agent("open", Map.of("path", str(args, "path")));
            case "save": return agent("invoke", Map.of("id", "Save"));
            case "save_as": return saveAs(Check.projectPath(str(args, "path"), Path.of(System.getProperty("user.home"))));
            case "notes": return notes(args.get("track") == null ? null : Check.trackSelector(plain(args.get("track"))));
            case "insert_file": return insertFile(str(args, "path"), (int) num(args, "track"),
                    args.get("beat") == null ? 0 : num(args, "beat"), "true".equals(String.valueOf(args.get("new_track"))));
            case "agent": {
                Map<String, String> a = new LinkedHashMap<>();
                if (args.get("args") instanceof Map<?, ?> m)
                    for (Map.Entry<?, ?> e : m.entrySet()) a.put(String.valueOf(e.getKey()), plain(e.getValue()));
                return agent(str(args, "cmd"), a);
            }
            default:
                throw new IllegalArgumentException("unknown op " + op
                        + " - ping, log, list_actions, run_action, open_project, save, save_as, notes, insert_file, agent");
        }
    }

    private static String str(Map<String, Object> args, String k) {
        Object v = args.get(k);
        if (v == null) throw new IllegalArgumentException("give " + k);
        return plain(v);
    }

    private static double num(Map<String, Object> args, String k) {
        return Double.parseDouble(str(args, k));
    }

    /**
     * Inserts an audio file onto an arranger track at a beat, the way a file dropped on the track lands: an
     * ArrangerClipInsertionPoint on the track's clip lane, then OUi.beI(File, lYN, Pv) - the same insert actions
     * (Rbf, "base-insert-actions ... About to insert the following files") as a drag from the browser.
     * track = the managed id of a float_core.track from `agent document root=document`. new_track=true drops it
     * below that track instead (ArrangerTrackInsertionPoint, the drop that makes a new track).
     */
    private static Object insertFile(String path, int trackId, double beat, boolean newTrack) throws Exception {
        // several files separated by '|' go in as one insert, like a multi-file drop (one Rbf with all paths)
        java.util.List<com.bitwig.base.io.Lpf> files = new java.util.ArrayList<>();
        for (String p : path.split("\\|")) {
            java.io.File f = new java.io.File(p);
            if (!f.isFile()) throw new IllegalArgumentException("no file " + p);
            files.add(new com.bitwig.base.io.Lpf(f));
        }
        var br = bridge();
        return onUi(() -> {
            Object o = com.bitwig.ramona.core.m1k.beI((com.bitwig.ramona.core.ytz) br.unz().get("document"), trackId);
            PiT t = o instanceof PiT p ? p : o instanceof com.bitwig.flt.document.core.master.sJU s ? s.ocs() : null;
            if (t == null) throw new IllegalArgumentException("id " + trackId + " is not a track: " + o);
            bitwig.obf.OUi ip = newTrack
                    ? new com.bitwig.flt.document.core.iface.clipboard.track.ArrangerTrackInsertionPoint(beat, t.QJW(),
                            bitwig.obf.UXW.beI, t.QJW().IDq(), null, t.cc_().PqZ().DYQ())
                    : new com.bitwig.flt.document.core.iface.clipboard.clip.ArrangerClipInsertionPoint(
                            t.ZNA(), beat, t.cc_().PqZ().DYQ(), null);
            boolean ok = ip.beI(new bitwig.obf.Rbf(files, Map.of()), lYN.beI, null);
            return Map.of("inserted", ok, "at", ip.toString());
        });
    }

    /**
     * Saves the current project to a file, as Save As does once its file panel returns: the panel's callback
     * (gEH.beI(Jpp, dwF, aCG, ...)) passes the chosen file to gEH.beI(aCG, File, false, false, Pv), which checks
     * the project can be saved and runs the save (com.bitwig.flt.app.y). The project then lives at that path.
     */
    private static Object saveAs(Path path) throws Exception {
        gEH a = app;
        if (a == null) throw new IllegalStateException("the application has not started yet");
        CompletableFuture<Boolean> done = new CompletableFuture<>();
        com.bitwig.base.async.Pv whenSaved = new com.bitwig.base.async.Pv() {
            @Override public void taskCompleted() { done.complete(true); }
            @Override public void beI(Exception e) { done.completeExceptionally(e); }
            @Override public void beI(String why) { done.completeExceptionally(new IllegalStateException(why)); }
        };
        bitwig.obf.aCG doc = onUi(() -> {
            bitwig.obf.aDE window = a.cCV(); // the active project window
            bitwig.obf.aCG d = window == null ? null : window.Hqm();
            if (d == null) throw new IllegalStateException("no project is open");
            a.beI(d, path.toFile(), false, false, whenSaved);
            return d;
        });
        Map<String, Object> r = new LinkedHashMap<>();
        try {
            r.put("saved", done.get(120, TimeUnit.SECONDS));
        } catch (java.util.concurrent.TimeoutException e) {
            r.put("saved", "no completion after 120 s");
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
        r.put("path", onUi(() -> doc.Anf().iEE())); // where the open project now lives
        return r;
    }

    /**
     * Notes through piano-roll-framework: every note of the clips holding the note editor's selected notes, or of
     * every clip on one track (a PiT found by name, PiT.cb_(), or 0-based index in a depth-first walk of the
     * document, ytz.vUU(null) = an object's children). selected = in the note editor's selection.
     */
    private static Object notes(Object track) throws Exception {
        var br = bridge();
        return onUi(() -> {
            List<Note> picked = List.of();
            try {
                picked = PianoRoll.selection(null).notes();
            } catch (Refused e) {
                if (track == null) throw new IllegalStateException("no notes selected in a note editor (" + e.getMessage()
                        + "); select some, or give track=<name|index>");
            }
            Set<Object> selected = Collections.newSetFromMap(new IdentityHashMap<>());
            Set<Object> clips = Collections.newSetFromMap(new IdentityHashMap<>());
            List<Object> order = new ArrayList<>();
            for (Note n : picked) {
                selected.add(n.bitwigNote());
                if (track == null && n.clip() != null && clips.add(n.clip().bitwigClip())) order.add(n.clip().bitwigClip());
            }
            String trackName = null;
            if (track != null) {
                Object doc = br.unz().get("document");
                if (doc == null) throw new IllegalStateException("no project is open");
                List<PiT> tracks = new ArrayList<>();
                walk((com.bitwig.ramona.core.ytz) doc, o -> { if (o instanceof PiT t) tracks.add(t); });
                PiT t = null;
                for (int i = 0; i < tracks.size(); i++)
                    if (track instanceof Integer n ? n == i : ((String) track).equalsIgnoreCase(tracks.get(i).cb_())) { t = tracks.get(i); break; }
                if (t == null) {
                    List<String> names = new ArrayList<>();
                    for (PiT x : tracks) names.add(x.cb_());
                    throw new IllegalArgumentException("no track " + track + " - tracks: " + names);
                }
                trackName = t.cb_();
                walk(t, o -> { if (PianoRoll.clip(o) != null && clips.add(o)) order.add(o); });
            }
            List<Object> out = new ArrayList<>();
            for (Object c : order) {
                List<Object> ns = new ArrayList<>();
                for (Note n : PianoRoll.clip(c).notesBetween(-1e9, 1e9)) {
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("pitch", n.key());
                    e.put("start", n.start());
                    e.put("length", n.end() - n.start());
                    e.put("velocity", (double) Math.round(n.velocity() * 127 * 1000) / 1000); // Bitwig holds 0-1
                    e.put("selected", selected.contains(n.bitwigNote()));
                    ns.add(e);
                }
                Map<String, Object> e = new LinkedHashMap<>();
                if (trackName != null) e.put("track", trackName);
                if (c instanceof com.bitwig.ramona.core.ytz y) e.put("clip_id", y.EN1());
                e.put("notes", ns);
                out.add(e);
            }
            return out;
        });
    }

    private static void walk(com.bitwig.ramona.core.ytz o, java.util.function.Consumer<Object> visit) {
        visit.accept(o);
        for (Object c : o.vUU(null))
            if (c instanceof com.bitwig.ramona.core.ytz y) walk(y, visit);
    }

    private static com.bitwig.flt.app.agent_debug.bNN bridge;

    private static synchronized com.bitwig.flt.app.agent_debug.bNN bridge() {
        if (bridge == null) {
            if (app == null) throw new IllegalStateException("the application has not started yet");
            bridge = new com.bitwig.flt.app.Dr3(app);
        }
        return bridge;
    }

    /** Agent-debug arguments are text: 3 not 3.0, true not "true". */
    private static String plain(Object v) {
        if (v instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf(d.longValue());
        return String.valueOf(v);
    }

    private static List<Object> listActions(String filter) throws Exception {
        String f = filter.toLowerCase(Locale.ROOT);
        return onUi(() -> {
            List<Object> r = new ArrayList<>();
            for (Object o : drf.EO().Pp3()) {
                dom a = (dom) o;
                String id = a.byf(), name = a.wGt();
                if (f.isEmpty() || id.toLowerCase(Locale.ROOT).contains(f)
                        || (name != null && name.toLowerCase(Locale.ROOT).contains(f))) {
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("id", id);
                    e.put("name", name);
                    r.add(e);
                }
            }
            return r;
        });
    }

    /** One agent-debug command; its reply is JSON text, returned parsed when it parses. */
    private static Object agent(String cmd, Map<String, String> args) throws Exception {
        Pv t;
        synchronized (DevTools.class) {
            if (table == null) {
                gEH a = app;
                if (a == null) throw new IllegalStateException("the application has not started yet");
                table = onUi(() -> new Pv(new ijY(new com.bitwig.flt.app.Dr3(a))));
            }
            t = table;
        }
        JSA r = t.beI(cmd, new LinkedHashMap<>(args));
        String text = r.Gef();
        r.beI();
        try { return Json.parse(text); } catch (IllegalArgumentException e) { return text; }
    }

    private static <T> T onUi(Supplier<T> s) throws Exception {
        CompletableFuture<T> f = new CompletableFuture<>();
        drf.EO().asyncExec(() -> {
            try { f.complete(s.get()); } catch (Throwable e) { f.completeExceptionally(e); }
        });
        try {
            return f.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw e.getCause() instanceof Exception x ? x : e;
        }
    }
}
