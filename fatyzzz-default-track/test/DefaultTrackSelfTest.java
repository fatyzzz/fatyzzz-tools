package io.github.fatyzzz.defaulttrack;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

public final class DefaultTrackSelfTest {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("presets").toFile();
        touch(root, "Audio 2.bwproject");
        touch(root, "b vocals.BWPROJECT");
        touch(root, "Drums/Kick.bwproject");
        touch(root, "Drums/notes.txt");
        touch(root, ".previous/Audio 2.bwproject");
        touch(root, "Drums/.previous/Kick.bwproject");

        List<String> p = Presets.list(root);
        check(p.equals(List.of("Audio 2.bwproject", "b vocals.BWPROJECT", "Drums/Kick.bwproject")), "list " + p);
        check(Presets.list(new File(root, "missing")).isEmpty(), "missing folder");

        String[] l = Presets.labels(p);
        check(l.length == 4 && l[0].equals("None") && l[1].equals("Audio 2") && l[2].equals("b vocals") && l[3].equals("Drums/Kick"), "labels");
        check(Presets.indexOf(p, "") == 0 && Presets.indexOf(p, null) == 0, "none index");
        check(Presets.indexOf(p, "Drums/Kick.bwproject") == 3, "index");
        check(Presets.indexOf(p, "gone.bwproject") == 0, "deleted preset shows None");
        check(Presets.at(p, 0).isEmpty() && Presets.at(p, 3).equals("Drums/Kick.bwproject") && Presets.at(p, 9).isEmpty(), "at");

        check("a".equals(Presets.presetFor(true, true, false, "a", "i")), "audio");
        check("i".equals(Presets.presetFor(true, false, true, "a", "i")), "instrument");
        check(Presets.presetFor(false, true, false, "a", "i") == null, "disabled");
        check(Presets.presetFor(true, true, false, "", "i") == null, "audio none");
        check(Presets.presetFor(true, false, true, "a", "") == null, "instrument none");
        check(Presets.presetFor(true, false, false, "a", "i") == null, "effect/other track type");
        check("a".equals(Presets.presetForNewTrack(true, true, false, 0, "a", "i")), "empty-space/controller audio track");
        check("i".equals(Presets.presetForNewTrack(true, false, true, 0, "a", "i")), "empty-space/controller instrument track");
        check(Presets.presetForNewTrack(true, true, false, 1, "a", "i") == null, "track that already has a device");
        check(Presets.presetForNewTrack(true, false, false, 0, "a", "i") == null, "effect track");
        check(Presets.presetForNewTrack(false, true, false, 0, "a", "i") == null, "disabled");
        check(Presets.presetForNewTrack(true, true, false, 0, "", "i") == null, "audio none");
        Object a = new Object(), b = new Object(), c = new Object(), d = new Object();
        java.util.Set<Object> files = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        files.add(a);
        files.add(b);
        check(Presets.allFromFiles(List.of(a, b), files), "dropped files");
        check(!Presets.allFromFiles(List.of(a, c), files), "a pasted clip among them");
        check(!Presets.allFromFiles(List.of(), files) && !Presets.allFromFiles(null, files), "no clips");
        check(Presets.added(List.of(a, b), List.of(a, c, b, d)).equals(List.of(c, d)), "added tracks");
        check(Presets.added(List.of(a), List.of(a)).isEmpty(), "nothing added");
        check("g".equals(Presets.trackColor(false, true, "g", "a")), "in a group: the group's color");
        check("a".equals(Presets.trackColor(false, false, "g", "a")), "top level: the track above");
        check(Presets.trackColor(false, false, null, null) == null, "top of the project: keep the preset's color");
        check(Presets.trackColor(true, true, "g", "a") == null && Presets.trackColor(true, false, null, "a") == null, "from preset");
        check(Presets.bypass(true, false), "Option held: plain track");
        check(!Presets.bypass(false, false), "no Option: preset");
        check(!Presets.bypass(true, true), "controller ignores Option");
        System.out.println("DEFAULT_TRACK_OK");
    }

    private static void touch(File root, String rel) throws Exception {
        File f = new File(root, rel);
        f.getParentFile().mkdirs();
        f.createNewFile();
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
