package io.github.fatyzzz.tracker;

import io.github.fatyzzz.tracker.core.Change;
import io.github.fatyzzz.tracker.core.Pattern;
import io.github.fatyzzz.tracker.core.Smf;
import io.github.fatyzzz.tracker.core.TNote;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Pattern <-> .mid file: export to ~/Music/fatyzzz-tracker (drag the file into Bitwig), import any file picked in a
 *  file dialog. */
final class Midi {
  private Midi() {}

  static final Path DIR = Path.of(System.getProperty("user.home"), "Music", "fatyzzz-tracker");
  static final long MAX_BYTES = 4 << 20;
  static final int MAX_NOTES = 20_000;

  /** Writes <track>-<clip>.mid; never overwrites (adds -2, -3, ...). Returns the status text with the final path. */
  static String export(Lane l) {
    if (l.clip == null) return "no clip to export";
    try {
      Files.createDirectories(DIR);
      String base = fileName(l.name + "-" + Glue.clipName(l.clip));
      Path f = DIR.resolve(base + ".mid");
      for (int i = 2; Files.exists(f); i++) f = DIR.resolve(base + "-" + i + ".mid");
      Files.write(f, Smf.write(l.pat, Glue.tempo(l.clip), l.name, 4, 4), java.nio.file.StandardOpenOption.CREATE_NEW); // shortcut: always 4/4, read the clip signature when 3/4 export is needed
      Glue.debug("exported " + f);
      return "exported " + home(f);
    } catch (Exception e) {
      Glue.log("export: " + e);
      return "export failed: " + e.getMessage();
    }
  }

  /** Letters and digits of any script stay; a leading dot would hide the file. */
  static String fileName(String s) {
    String n = s.replaceAll("[^\\p{L}\\p{N}._-]+", "_").replaceAll("^[._]+", "");
    return n.isEmpty() ? "pattern" : n.substring(0, Math.min(n.length(), 120));
  }

  private static String home(Path f) {
    String h = System.getProperty("user.home"), p = f.toString();
    return p.startsWith(h) ? "~" + p.substring(h.length()) : p;
  }

  /** Cmd+I: a file dialog, then the file replaces the cursor lane's notes as one undo step. Dialog and parsing run
   *  off the UI thread; the edit is made on it. */
  static void importInto(State s) {
    if (s.L().prClip == null) { s.status = s.L().clip == null ? "nothing to write to: click a note clip first" : "audio clip: notes cannot be written here"; return; }
    s.status = "pick a MIDI file...";
    Object into = s.L().clip; // the dialog does not block Bitwig: the user may pick another clip meanwhile
    Thread t = new Thread(() -> {
      Path f = choose();
      Object read; // Smf.Read, or the error text
      try { read = f == null ? "import cancelled" : read(f); } catch (Exception e) { Glue.log("import: " + e); read = "import failed: " + e.getMessage(); }
      Object r = read;
      Glue.ui(() -> Glue.guard("import", () -> {
        if (r instanceof Smf.Read sr) finish(s, sr, into); else s.status = (String) r;
        s.repaint();
      }));
    }, "fatyzzz tracker import");
    t.setDaemon(true);
    t.start();
  }

  private static Smf.Read read(Path f) throws java.io.IOException {
    if (!Files.exists(f)) throw new java.io.IOException("no file dialog here: put the file at " + home(f));
    long size = Files.size(f);
    if (size > MAX_BYTES) throw new java.io.IOException(f.getFileName() + " is " + size / 1024 + " KB, the limit is " + MAX_BYTES / 1024 + " KB");
    Smf.Read r = Smf.readFile(Files.readAllBytes(f));
    if (r.notes().size() > MAX_NOTES) throw new java.io.IOException(r.notes().size() + " notes, the limit is " + MAX_NOTES);
    return r;
  }

  private static void finish(State s, Smf.Read r, Object into) {
    Lane l = s.L();
    if (l.clip != into) { s.status = "import cancelled: another clip was picked while the dialog was open"; return; }
    if (l.prClip == null) { s.status = "import: the clip is gone"; return; }
    Pattern p = l.pat;
    double len = Glue.length(l.clip);
    if (!(len > 0)) len = p.rows() * p.rowBeats();
    List<Change> ch = new ArrayList<>();
    for (TNote n : p.notesInRows(0, p.rows())) ch.add(new Change.Remove(n.id()));
    int added = 0, skipped = 0;
    for (TNote n : r.notes()) {
      if (n.start() >= len - 1e-9) { skipped++; continue; }
      ch.add(new Change.Add(n.channel(), n.key(), n.start(), Math.min(n.duration(), len - n.start()), n.velocity()));
      added++;
    }
    s.apply(ch, "import MIDI");
    if (!s.status.isEmpty()) return; // the edit failed or EDIT is off: that text stays
    s.status = "imported " + added + " notes" + (skipped > 0 ? ", " + skipped + " after the clip end skipped" : "")
        + (r.skippedTracks() > 0 ? ", " + r.skippedTracks() + " more tracks with notes skipped (only the first is read)" : "");
    Glue.debug("import: " + s.status);
  }

  /** The OS file dialog; null when cancelled. Without one (no dialog tool installed) DIR/import.mid is read. */
  private static Path choose() {
    String os = System.getProperty("os.name", "").toLowerCase();
    String[] cmd = os.contains("mac")
        ? new String[] {"osascript", "-e", "POSIX path of (choose file with prompt \"MIDI file for the tracker\" of type {\"mid\", \"midi\", \"public.midi-audio\"})"}
        : os.contains("win")
        ? new String[] {"powershell", "-NoProfile", "-Command", "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.OpenFileDialog; $d.Filter = 'MIDI files|*.mid;*.midi'; if ($d.ShowDialog() -eq 'OK') { $d.FileName }"}
        : new String[] {"zenity", "--file-selection", "--title=MIDI file for the tracker", "--file-filter=*.mid *.midi"};
    try {
      Process pr = new ProcessBuilder(cmd).redirectErrorStream(false).start();
      String out = new String(pr.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
      pr.waitFor();
      return out.isEmpty() ? null : Path.of(out); // empty = cancelled (osascript and zenity exit non-zero then)
    } catch (java.io.IOException e) {
      Glue.log("import: no file dialog (" + e.getMessage() + "), reading " + DIR.resolve("import.mid"));
      try { Files.createDirectories(DIR); } catch (java.io.IOException ignored) { }
      return DIR.resolve("import.mid");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return null;
    }
  }
}
