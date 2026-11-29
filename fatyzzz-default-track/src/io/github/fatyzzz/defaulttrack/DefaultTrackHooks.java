package io.github.fatyzzz.defaulttrack;

import bitwig.obf.BRd; // turns dropped/inserted sample files into clips
import bitwig.obf.GRp; // a track selection (the inserted track gets selected)
import bitwig.obf.bBY; // the empty space below/around the tracks (arranger headers, mixer, launcher): its context menu
import bitwig.obf.OUi; // an insertion point; beI(aaq, lYN, Pv) inserts clipboard content there (in an undo step)
import bitwig.obf.UXW; // track kind: beI = normal tracks
import bitwig.obf.XAe; // app info: unz() the version string documents are loaded with
import bitwig.obf.aaq; // clipboard content
import bitwig.obf.fV; // track type: Gef = AUDIO, beI = INSTRUMENT
import bitwig.obf.gwa; // packaged files: beI(File) unpacks a project's plug-in states
import bitwig.obf.lYN; // paste flags: beI = none; beI(rtB, boolean) sets one
import bitwig.obf.oKd;
import bitwig.obf.ofZ; // new clips to insert (from files)
import bitwig.obf.PiT; // a track with a type: jTT() its fV // the track view's "create track of type" handler
import bitwig.obf.rtB; // paste flag: Gef = copy
import bml.api.Arg;
import bml.api.At;
import bml.api.Bml;
import bml.api.Hook;
import bml.api.Return;
import bml.api.This;
import bml.notifications.Notifications;
import com.bitwig.base.async.Pv;
import com.bitwig.flt.control_surface.proxy.ApplicationProxy; // controller API: Application.createAudioTrack etc.
import com.bitwig.flt.document.core.iface.clipboard.track.TrackHeaderInsertionPoint;
import com.bitwig.flt.document.core.iface.uVN; // a track group; beI(zCn, int, boolean, GRp) inserts a track at an index
import com.bitwig.flt.document.core.iface.zCn; // a track
import com.bitwig.flt.document.core.iface.clipboard.track.PPR; // track clipboard content
import com.bitwig.flt.document.core.master.Chu;
import com.bitwig.flt.document.core.master.CmH;
import com.bitwig.flt.document.core.master.Dlh; // a document; beI(File, String) loads one
import com.bitwig.flt.document.core.master.GJy; // a track group (the document's root: CmH.svk())
import com.bitwig.flt.document.core.master.sJU; // a track: YQe() its device chain (k3K)
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * oKd.Gef(fV) is what Add Audio Track / Add Instrument Track run (action, shortcut, track menus, touch tool; the empty-space menu and controller API: see below): it makes a
 * new empty track and inserts it through the clipboard path at the right place (one undo step, the new track
 * selected). We swap only that insert's content for the preset's tracks, copied the way noctweaks-track-presets
 * adds a preset (load the .bwproject, take its top-level tracks, insert them with the copy flag). Paste, duplicate,
 * loading a project or preset, undo/redo, the new-track browser and file drops don't run this method.
 */
public final class DefaultTrackHooks {
    private DefaultTrackHooks() {}

    private static final Bml.Mod MOD = Bml.mod(Options.MOD_ID);
    private static final ThreadLocal<fV> TYPE = new ThreadLocal<>();
    private static final Set<String> WARNED = new HashSet<>();

    @Hook(id = "new-track-type", target = oKd.class, method = "Gef(LfV;)V", at = At.ENTRY)
    public static void newTrack(@Arg(0) fV type) {
        TYPE.set(type);
    }

    @Hook(id = "new-track-insert", target = oKd.class, method = "Gef(LfV;)V", at = At.REPLACE_CALL,
            callOwner = OUi.class, call = "beI(Laaq;LlYN;Lcom/bitwig/base/async/Pv;)Z")
    public static boolean insert(OUi at, aaq content, lYN flags, Pv done) {
        fV type = TYPE.get();
        TYPE.remove();
        PPR preset = null;
        try {
            String rel = Presets.presetFor(Options.enabled, type == fV.Gef, type == fV.beI,
                    Options.audioPreset, Options.instrumentPreset);
            if (rel != null) preset = load(new File(Presets.folder(), rel));
        } catch (Throwable t) {
            MOD.log("default track: preset load failed", t);
        }
        if (preset != null) {
            try {
                return at.beI(preset, lYN.beI.beI(rtB.Gef, true), done);
            } catch (Throwable t) {
                MOD.log("default track: inserting the preset failed, adding the empty track", t);
            }
        }
        return at.beI(content, flags, done);
    }

    // ---- new empty tracks that don't go through oKd.Gef ----
    //
    // The context menu of the empty space in the track list (bBY: below the tracks in the arranger header column, the
    // mixer, the launcher) rebinds Add Audio/Instrument Track to its own bBY.beI(fV), and the controller API's
    // Application.createAudioTrack/createInstrumentTrack run ApplicationProxy.doCreate*Track. All three make the empty
    // track with uVN.beI(fV) and insert it with uVN.beI(zCn, index, false, selection). We replace only that insert:
    // the preset's tracks go in at the same index through the same clipboard insert oKd uses (one undo step). There is
    // no lower point to hook: below these the empty-track factory (GJy.Gef(fV)) and the track insert (GJy.MgQ) are
    // shared with project loading, DAWproject import, file drops, slicing, paste and undo.

    @Hook(id = "empty-space-new-track", target = bBY.class, method = "beI(LfV;)LYCD;", at = At.REPLACE_CALL,
            callOwner = uVN.class, call = "beI(Lcom/bitwig/flt/document/core/iface/zCn;IZLGRp;)V")
    public static void emptySpaceInsert(uVN group, zCn track, int index, boolean flag, GRp selection) {
        if (!presetInstead(group, track, index)) group.beI(track, index, flag, selection);
    }

    // Controller scripts asking for a new audio/instrument track get the preset too: it is a new empty track like any
    // other, and the script still finds a track of that type at the index it asked for.
    @Hook(id = "controller-new-audio-track", target = ApplicationProxy.class, method = "doCreateAudioTrack(I)V",
            at = At.REPLACE_CALL, callOwner = uVN.class, call = "beI(Lcom/bitwig/flt/document/core/iface/zCn;IZLGRp;)V")
    public static void controllerAudioInsert(uVN group, zCn track, int index, boolean flag, GRp selection) {
        if (!presetInstead(group, track, index)) group.beI(track, index, flag, selection);
    }

    @Hook(id = "controller-new-instrument-track", target = ApplicationProxy.class, method = "doCreateInstrumentTrack(I)V",
            at = At.REPLACE_CALL, callOwner = uVN.class, call = "beI(Lcom/bitwig/flt/document/core/iface/zCn;IZLGRp;)V")
    public static void controllerInstrumentInsert(uVN group, zCn track, int index, boolean flag, GRp selection) {
        if (!presetInstead(group, track, index)) group.beI(track, index, flag, selection);
    }

    /** Inserts the preset's tracks at index instead of track; false: insert track as Bitwig would. */
    private static boolean presetInstead(uVN group, zCn track, int index) {
        try {
            if (!(track instanceof PiT p)) return false;
            fV type = p.jTT();
            String rel = Presets.presetForNewTrack(Options.enabled, type == fV.Gef, type == fV.beI, p.YQe().IvP().size(),
                    Options.audioPreset, Options.instrumentPreset);
            if (rel == null) return false;
            PPR preset = load(new File(Presets.folder(), rel));
            if (preset == null) return false;
            return new TrackHeaderInsertionPoint(group, UXW.beI, index).beI(preset, lYN.beI.beI(rtB.Gef, true), null);
        } catch (Throwable t) {
            MOD.log("default track: inserting the preset failed, adding the empty track", t);
            return false;
        }
    }

    // ---- audio tracks Bitwig makes for audio files dropped into empty space ----
    //
    // BRd turns each dropped/inserted sample file into a clip (its private beI(ffm, j2X, boolean): the place trim's
    // poA hook sits under). Dropped below the tracks, the clips (ofZ) go to GJy.beI(ofZ, int, double, boolean, Pws),
    // which opens the undo step "insert track with clip" and calls the package-private 6-argument variant that makes
    // the track(s) and adds the clips; the launcher has the same pair with (ofZ, int, int, boolean, Eoh). We note the
    // group's tracks when that variant starts and, before it returns (still inside the drop's undo step), copy the
    // preset's devices into the audio tracks it added. Clips, names and everything else Bitwig set stay as they are.
    // Pasted or duplicated clips aren't made by BRd, drops onto a track go to the track's own clip insert, and
    // opening a project, undo/redo don't run these methods.

    private static final Set<Object> FROM_FILES = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private static final ThreadLocal<List<sJU>> BEFORE = new ThreadLocal<>();

    @Hook(id = "drop-clip-from-file", target = BRd.class, method = "beI(Lffm;Lj2X;Z)Ljava/lang/Object;", at = At.WRAP_RETURN,
            allReturns = true)
    public static Object clipFromFile(@Return Object clip) {
        if (clip != null) FROM_FILES.add(clip);
        return clip;
    }

    @Hook(id = "drop-new-tracks-start", target = GJy.class,
            method = "beI(LofZ;IDZLPws;Lcom/bitwig/flt/document/core/master/Chu;)V", at = At.ENTRY)
    public static void arrangerStart(@This GJy group, @Arg(0) ofZ clips, @Arg(5) Chu other) {
        start(group, clips, other);
    }

    @Hook(id = "drop-new-tracks-end", target = GJy.class,
            method = "beI(LofZ;IDZLPws;Lcom/bitwig/flt/document/core/master/Chu;)V", at = At.BEFORE_RETURN)
    public static void arrangerEnd(@This GJy group) {
        end(group);
    }

    @Hook(id = "drop-new-tracks-start-launcher", target = GJy.class,
            method = "beI(LofZ;IIZLEoh;Lcom/bitwig/flt/document/core/master/Dlh;)V", at = At.ENTRY)
    public static void launcherStart(@This GJy group, @Arg(0) ofZ clips, @Arg(5) Dlh other) {
        start(group, clips, other);
    }

    @Hook(id = "drop-new-tracks-end-launcher", target = GJy.class,
            method = "beI(LofZ;IIZLEoh;Lcom/bitwig/flt/document/core/master/Dlh;)V", at = At.BEFORE_RETURN)
    public static void launcherEnd(@This GJy group) {
        end(group);
    }

    private static void start(GJy group, ofZ clips, Object other) {
        BEFORE.remove();
        try {
            // other != null: called by another operation, not the drop's own public entry
            if (other != null || Presets.presetFor(Options.enabled, true, false, Options.audioPreset, "") == null) return;
            if (!Presets.allFromFiles(clips.iMb(), FROM_FILES)) return;
            BEFORE.set(tracks(group));
        } catch (Throwable t) {
            MOD.log("default track: drop check failed, tracks left as they are", t);
        }
    }

    private static void end(GJy group) {
        List<sJU> before = BEFORE.get();
        BEFORE.remove();
        if (before == null) return;
        try {
            List<PiT> audio = new ArrayList<>();
            for (sJU t : Presets.added(before, tracks(group))) {
                if (t instanceof PiT p && p.jTT() == fV.Gef) audio.add(p);
            }
            if (audio.isEmpty()) return;
            String rel = Presets.presetFor(Options.enabled, true, false, Options.audioPreset, "");
            File file = new File(Presets.folder(), rel);
            sJU source = presetTrack(file);
            if (source == null) return;
            List<?> devices = source.YQe().IvP();
            if (devices.isEmpty()) return;
            MOD.log("default track: " + devices.size() + " device(s) from " + file.getName() + " on " + audio.size()
                    + " dropped track(s)");
            // the same call Bitwig uses to carry a track's devices over when merging projects (BYh); copy flag on
            for (PiT p : audio) p.YQe().beI(new ArrayList<>(devices), 0, true, null);
        } catch (Throwable t) {
            MOD.log("default track: adding the preset's devices to dropped tracks failed", t);
        }
    }

    private static List<sJU> tracks(GJy group) {
        List<sJU> out = new ArrayList<>();
        for (int i = 0; i < group.qaW(); i++) out.add(group.VNw(i));
        return out;
    }

    /** The preset's first top-level track, or null (logged and toasted once per file). */
    private static sJU presetTrack(File file) {
        List<Object> tracks = loadTracks(file);
        return tracks == null ? null : (sJU) tracks.get(0);
    }

    /** The preset's top-level tracks as clipboard content, or null (logged and toasted once per file). */
    private static PPR load(File file) {
        List<Object> tracks = loadTracks(file);
        if (tracks == null) return null;
        MOD.log("default track: adding " + tracks.size() + " track(s) from " + file.getName());
        return PPR.beI(tracks, UXW.beI);
    }

    /** The preset's top-level tracks, or null (logged and toasted once per file). */
    private static List<Object> loadTracks(File file) {
        if (!file.isFile()) return fail(file, "not found", null);
        try {
            gwa.beI(file); // unpack plug-in states, as Bitwig does for packaged files
        } catch (Throwable ignored) {
            // none inside
        }
        CmH doc;
        try {
            doc = CmH.beI(file, XAe.unz());
        } catch (Throwable t) {
            return fail(file, "can't be loaded", t);
        }
        GJy root = doc == null ? null : doc.svk();
        List<Object> tracks = new ArrayList<>();
        for (int i = 0; root != null && i < root.qaW(); i++) tracks.add(root.VNw(i));
        if (tracks.isEmpty()) return fail(file, "has no tracks", null);
        return tracks;
    }

    private static <T> T fail(File file, String why, Throwable t) {
        String msg = "Default track preset " + file.getName() + " " + why + ", kept the empty track";
        if (t == null) MOD.log("default track: " + file + " " + why);
        else MOD.log("default track: " + file + " " + why, t);
        synchronized (WARNED) {
            if (!WARNED.add(file.getPath())) return null;
        }
        try {
            Notifications.toast(msg);
        } catch (Throwable ignored) {
            // notifications missing: the log line is enough
        }
        return null;
    }
}
