# Piano Roll: fatyzzz Tracker

A tracker panel for Bitwig Studio. It shows the note clip you have open as a list of rows going down the
screen, like a spreadsheet: time runs downwards, each row is a short step (a 16th note by default), and each
row can hold a note. You type notes with the computer keyboard as if it were a piano, and press Enter to hear
a row. Nothing is copied out of Bitwig: the tracker edits the clip's real notes, so Bitwig plays exactly what
you see, and each edit is one Bitwig Undo step.

You do not need to know trackers. The First minute below is enough to start; the Words list explains the rest.

## Where to find it

- **The Tracker button in Bitwig's bottom bar**, after Detail Editor / Devices / Mixer. A click shows the
  Tracker in the lower panel (or closes it). Display profiles without a lower panel (Tablet, some multi-monitor
  windows) do not show it.
- **Commander → "Show Tracker"**. It has no key until you give it one in **Settings → Shortcuts**.
- **Settings → Shortcuts → fatyzzz Tracker**: *Step Audition*, *Step Audition All Tracks*, *Stop All Notes*
  (see Shortcut actions below).
- **Settings → Mods → fatyzzz Tracker**: options.

## First minute

1. In Patchbay, tick **Piano Roll: fatyzzz Tracker** and restart Bitwig. It needs four "Framework" mods, which
   are ticked along with it.
2. Click the **Tracker button** in the bottom bar.
3. Click a **note clip** on an instrument track (arranger or launcher). The panel shows it as rows.
   No clip yet? Double-click an empty spot on an instrument track to make one.
4. **Click the panel.** Until you do, your keys go to Bitwig. The panel tells you so, and its cursor is grey.
5. Press **Z X C V B N M**: these are the white keys C D E F G A B; **S D G H J** above them are the black keys;
   the **Q W E R T Y U** row is one octave higher. Each press writes the note on the cursor row, plays it through
   the track's instrument and moves the cursor down.
6. Go back up with the **Up arrow** to a row with a note and press **Enter**: you hear that row, Bitwig's
   transport stays stopped, and the cursor moves down. Press Enter again for the next row. **Space** starts
   Bitwig as usual.
7. **Cmd+Z** undoes any tracker edit. **Esc** switches writing off: keys then only play, nothing is written.
   Press **?** to see every key.

Numbers in the panel are **hexadecimal**: 0-9, then A-F for 10-15. Row `10` is the 17th row (they count from
`00`); velocity `7F` (127) is the loudest, `40` is about half.

## Words

| Word | Meaning |
|---|---|
| Tracker | A note editor where time runs down the screen in rows and you type notes with the keyboard. |
| Pattern | The clip shown in the panel. Its rows cover the clip's length. |
| Row | One time step. Row numbers are hex (00, 01 ... 0F, 10). Bar and beat rows are shaded. |
| LPB | Lines (rows) per beat. 4 = one row is a 16th note, 8 = a 32nd. Toolbar field, F3 / F4. |
| Step | How many rows the cursor jumps down after you type a note. 0 = stay. Option+0-9. |
| Oct | Octave of the note keys. At Oct 3, Z is C-3. Toolbar field, F1 / F2. |
| Note names | Like Bitwig's: `C-3` is middle C (MIDI 60), `C#3` the next key, `C-4` an octave up. |
| Note column | One note at a time per column. A chord uses several columns side by side. |
| OFF | Ends the note above it, at that row. In a tracker a note otherwise lasts until the next note in its column. |
| Vel | Velocity: how hard the note is hit, `00`-`7F` (`7F` loudest). Always shown. |
| Dly | Delay: the note starts late inside its row, `00`-`FF` (`80` = half a row). |
| Pan | Left / right: `00` left, `80` centre, `FF` right. |
| Tmb | Timbre (per-note brightness, MPE): `00`-`FF`, `80` neutral. |
| Prs | Pressure (per-note aftertouch): `00`-`FF`. |
| Chc | Chance that the note plays: `FF` always, `80` half the time. |
| Fx | Command column: a letter and two hex digits, see Fx commands. |
| `..` / `...` | Empty or default value. A `~` marks an expression drawn as a curve in the piano roll. |
| EDIT | Write mode (Esc). Off: keys only play. |
| Audition | Hearing a note or row through the track's instrument without starting Bitwig. |
| Sync / Free | Sync: the pattern plays when Bitwig plays. Free: the tracker loops the pattern on its own clock and tempo while Bitwig stays stopped (F8). |
| Follow | The view scrolls with the playhead (F6). |
| All tracks | Every track side by side, each showing its clip at the same place in the arranger (F11 or Cmd+T). |

## Keys (while the panel has focus)

On Windows and Linux read **Ctrl** for Cmd and **Alt** for Option; the `?` list shows the right names for your
system. On a Mac the F-keys need **Fn** (Fn+F7), unless *Use F1, F2, etc. keys as standard function keys* is on
in System Settings → Keyboard. F11 is macOS *Show Desktop* by default, so use **Cmd+T** for the all-tracks view.
Every F-key action also has a toolbar control, a menu item or a Cmd key.

**Navigate**

| Key | Does |
|---|---|
| Up / Down, Home / End | row up / down, first / last row |
| PageUp / PageDown | one bar up / down; on the first / last row a second press goes to the previous / next arranger clip of the track |
| Left / Right | the note, then each digit of the shown columns, then the next column and track |
| Tab / Shift+Tab | next / previous track in the all-tracks view, else next / previous note column |
| Option+Left / Option+Right | previous / next track; Bitwig selects it too. With no clip bound: the last / first track with a clip |
| Shift + any of the above, Shift+click | select a block (down to single value columns); Tab keeps it |
| Cmd+A | select the whole pattern |

**Edit**

| Key | Does |
|---|---|
| Z S X D C V G B H N J M , L . ; / | notes, lower octave (Z = C of the octave in Oct) |
| Q 2 W 3 E R 5 T 6 Y 7 U I 9 O 0 P [ = ] | notes, one octave up. A note sounds while the key is held |
| Shift+note key | with a scale set (`...` menu): the scale's chord on that note, in this and the next two columns. Without a scale: the note goes into the next column of the row |
| ` or Caps Lock; A or 1 in the note column | note off (OFF): ends the note above |
| 0-9, A-F in Vel / Dly / Pan / Tmb / Prs / Chc | hex value: first digit, then the second, then the cursor steps down |
| Fx column: letter, then two hex digits | Fx command, run when the last digit is typed (see Fx commands) |
| Backspace (the Mac key labelled "delete"), Fn+Delete | clear what is under the cursor: the note (the note above then lasts to the next note again), or just that value; or the whole selection |
| Shift+Backspace | remove the row in the cursor column: the notes below in that column move up one row |
| Cmd+Shift+Backspace | remove the row in every column of the track |
| Option+Backspace or Insert | insert an empty row in the cursor column: the notes below move down. With Cmd: in every column. Also "Insert row" in the `...` menu |
| Esc | EDIT (write mode) on / off. Closes the key list first |
| Option+0 ... Option+9 | Step |
| Cmd+C / Cmd+X / Cmd+V | copy / cut / paste (overwrites). Cmd+Shift+V pastes mixed (only into empty cells) |
| Cmd+Up / Cmd+Down (also Cmd+F1 / Cmd+F2) | transpose the selection or the cursor note a semitone (a scale step with a scale). With Shift: an octave |
| Cmd+L | interpolate velocities in the selection: a straight line from the first to the last note of each column (needs 3 notes) |
| Cmd+M | mute / unmute the note (Bitwig's note mute; drawn dim) |
| Cmd+E | export the pattern as a MIDI file to `~/Music/fatyzzz-tracker/<track>-<clip>.mid` (never overwrites: adds -2, -3; the status line shows the path) |
| Cmd+I | import a MIDI file into the pattern (replaces its notes; one Undo step; the status line says how many notes came in) |

**Play**

| Key | Does |
|---|---|
| Enter / keypad Enter | hear the row on this track, move Bitwig's playhead there, then step down. On the last row it goes on into the next clip |
| Option+Enter | hear the cursor column only |
| Shift+Enter | hear the row on every track, also inside groups (unmuted clips and notes) |
| Cmd+Enter | play from the cursor to the end of the pattern; again to stop |
| Space | Sync: Bitwig play / stop. Free: Free play / stop |
| Shift+Space | play from the cursor row |
| F7 | Free play / stop (Free mode) |
| Shift+F7 | record: notes typed while Free plays land on the playing row |
| F8 | Sync / Free. Switching while playing carries on from the same position |
| F6 | Follow on / off |
| F9 | a new row cuts the notes still sounding (choke) / lets them ring |
| F10 | how long Enter plays a note: as written / one row / until the next note |
| F12 | stop all notes the tracker started, on every track |

**View**

| Key | Does |
|---|---|
| F1 / F2, keypad / and * | octave down / up |
| F3 / F4 | fewer / more rows per beat (LPB, 1-32). Saved with the clip |
| F5 | after typing, jump to the next note in the column instead of by Step |
| F11 or Cmd+T | all tracks side by side |
| Cmd+= / Cmd+- / Cmd+0 | bigger / smaller / normal size (also the `Aa` field) |
| ? or Cmd+/ | the key list (Esc or a click closes it; the wheel scrolls it). Keys do not edit the clip while it is open |

Other Cmd keys go to Bitwig as usual (save, Undo...).

## Fx commands

Type a letter in the Fx column, then two hex digits. The command runs once, when the last digit is typed, on
the note(s) starting on that row; the cells then show what it changed and the status line says what was done
(for example "R44: 3 retriggers" when only 3 of the 4 fit in the row). The command text itself is not kept: a Bitwig clip stores notes, not
commands, and typing it again does not run it twice. Cmd+Z undoes it.

| Fx | Range | Does |
|---|---|---|
| `Dxx` | `00`-`FF` | delay: the note starts xx/256 of a row late (`80` = half a row) |
| `Vxx` | `00`-`7F` | velocity |
| `Pxx` | `00`-`FF` | pan: `00` left, `80` centre, `FF` right |
| `Cxx` | `01`-`FF` | cut: the note ends after xx ticks (12 ticks = one row); never makes a note longer |
| `Rxy` | x `2`-`F`, y `1`-`B` | retrigger: x notes in total (as many as fit in the row), y ticks apart (`R34`: 3 notes a third of a row apart) |
| `Axy` | x, y `0`-`F` | arpeggio: the row is split in three, playing the note, the note + x semitones, the note + y semitones |

R and A write real notes into the clip, in the same column as the original.

## Mouse and toolbar

- Click a cell to put the cursor on that digit; Shift+click or drag selects; the wheel scrolls rows (sideways
  swipe: tracks in the all-tracks view).
- Toolbar: EDIT, Oct / Step / LPB fields, Follow, Sync│Free (in Free also Play, Rec and the Free tempo field), the
  column switches Vel│Dly│Pan│Tmb│Prs│Chc│Fx of the cursor's track (Vel is always shown), `Aa` = size, `...`,
  `?`. Number fields take the wheel, a vertical drag or a click: left half lowers, right half raises.
- Every control shows its name and key as a tooltip and in the hint bar at the bottom.
- Track headers: the track's colour, name and clip name; `M` / `S` mute or solo a note column for the tracker's
  own playback (Enter, Free play), not for Bitwig. A click on a track name selects the track.
- Right-click anywhere or `...`: Insert row, the column switches, next-note step, all tracks, centred cursor,
  choke, audition length, scale and root, decimal row numbers, theme, key list.
- The clips of the track show as a strip when there is room; rows past the clip's end (or loop end) are dimmed:
  notes there do not play.

## Look

The panel takes Bitwig's theme colours and font (custom themes too) and the track colours; `...` → Theme or
Settings switches to the Renoise or Buzz palette. Cursor = accent colour, grey while the panel does not have the
keyboard; while EDIT is on the cursor is a filled block and the grid has a red frame. Playhead = a band and a
marker in the row gutter, white in Sync, blue in Free.

## Settings

**Settings → Mods → fatyzzz Tracker**: theme (Bitwig, Renoise, Buzz), text size, keep the cursor row centred,
EDIT on when the panel opens, a new row cuts sounding notes, default rows per beat / step / octave (for clips the
tracker has not seen yet), debug log (for bug reports).

The tracker remembers each clip's rows per beat, note column layout, shown columns and column mute/solo by
itself (in the mod's settings, not in the project).

Key remaps: lines `remap.<key>=<key>` in the mod's `settings.properties` (Bitwig key names, lower case;
`remap.f5=f7` makes F5 do what F7 does). The file sits in BML's folder for the mod; on macOS that is
`~/Library/Application Support/BML/mods/fatyzzz-tracker/settings.properties`. Edit it while Bitwig is closed.
The `?` list shows remapped keys.

## Shortcut actions

In **Settings → Shortcuts → fatyzzz Tracker** (also in the Commander). They act on the Tracker panel that has focus.

| Action | Does |
|---|---|
| Show Tracker | shows / hides the panel (from the Panels framework) |
| Step Audition | same as Enter |
| Step Audition All Tracks | same as Shift+Enter |
| Stop All Notes | same as F12; works from anywhere |

## Requirements and supported versions

- BML / Patchbay with these frameworks (Patchbay installs and ticks them): Panels (panel-management-framework
  0.3.0-dev.8), Piano Roll (piano-roll-framework 0.2.0-dev.1), Actions and Menus (action-menu-composition-framework
  0.9.0-dev.4), Settings (preferences-composition-framework 1.0.0).
- Built against Bitwig 6.1.7 for macOS. Other versions load through BML map packs (`*-auto1`).

| Bitwig | macOS | Windows / Linux |
|---|---|---|
| 6.1.7 | tested live | experimental, not tested |
| 6.1.10 | tested live (map pack macos-6.1.10-auto1) | experimental, not tested (windows/linux-6.1.10-auto1) |
| 6.1.8, 6.1.9, 6.1-6.1.6 | expected to work, not tested | experimental, not tested |
| 6.0.x, 6.2 and later | not supported | not supported |

## Known limits

- Hearing auditions has been confirmed through logs only; the listening test is still open (see Testing).
- Enter, Free play and Cmd+Enter send notes from the tracker, 2-4 ms late; Bitwig's own playback is exact.
- Enter moves Bitwig's playhead, and with it the play-start marker (only while Bitwig is stopped).
- MIDI files: chance, pan, timbre and pressure are not exported or imported; muted notes are left out; tracker
  column mute/solo is ignored (all columns are exported). From a file with several tracks only the first track
  with notes is imported (the status line says how many were skipped). Notes past the clip end are skipped.
- MIDI files live in `~/Music/fatyzzz-tracker` on every system (Windows: your Music folder, which OneDrive may move).
  To drag a pattern into Bitwig or another program, drag the exported file from Finder / Explorer; dragging out of
  the panel is not there yet.
- The tracker clipboard lives only until Bitwig quits.
- Rows per beat, column layout and column mute/solo are kept by this mod per clip, not in the project: on another
  computer the clip opens with the defaults. What plays never depends on them.
- A Pan / Tmb / Prs cell shows the start of a curve drawn in the piano roll (marked `~`); typing a value there
  replaces the curve with that value.
- Velocity tops out at `7F`; Fx commands are not stored (see Fx commands).
- Windows / Linux: untested; the font fallback may pick a non-monospace font.

## Not there yet

- Free play does not run on into the next clip (it loops the pattern); no new / clone / reorder patterns.
- Launcher clips: editing and audition work, but the playhead, Follow, all tracks and track switching follow arranger clips only.
- Recording stores the row you hit, not how long you held the key.
- Creating a clip from the tracker; changing the pattern length (change the clip length in Bitwig).
- Scrolling sideways inside one track with many columns; MIDI CC / automation columns; an instrument column.
- Hearing only the selected tracks; a Free loop range; time signatures other than 4/4 (a bar is 4 beats).

## Development

    tools/build.sh tracker && tools/install.sh fatyzzz-tracker && tools/relaunch.sh

`tools/install.sh` copies the build into the install Patchbay Launcher starts (or `BML=...`) and ticks the mod in
`~/Library/Application Support/BML/enabled-mods.properties` if it is not listed there yet.

Core self-test (no Bitwig needed), prints `TRACKER_CORE_OK`:

    J=.cache/jdk25/Contents/Home/bin; $J/javac -d /tmp/tcore $(find tracker/src/io/github/fatyzzz/tracker/core tracker/test -name '*.java') && $J/java -ea -cp /tmp/tcore TrackerCoreSelfTest

## Testing

Live checks on a Polysynth track with a note clip, panel clicked:

1. Press Z: you hear C-3 and it stops when the key goes up; the piano roll shows C3. The track does not need to be armed.
2. Enter on three rows with notes: each row is heard, Bitwig's playhead steps, the transport stays stopped.
3. Shift+Enter on a row with notes on several tracks, one inside a group: all heard; then F12: silence.
4. F9 (ring), F10 "until the next note", Enter through a pad: notes end; hold Z, press X, release Z, release X: nothing left sounding.
5. Hold a note key and click the arranger, or close the panel: the note stops.
6. Backspace clears one note (no OFF left behind); Shift+Backspace moves only the cursor column up; Option+Backspace inserts a row.
7. Type `R34` in the Fx column of a note: 3 notes in the same column, the status line names the command, the Fx cell shows no text afterwards; Cmd+Z removes them.
8. F8, then Space: Free play starts, Bitwig stays stopped; change the Free tempo field: the speed follows.
9. Cmd+E twice on the same clip: two files, the status line shows the path; Cmd+I brings a file back in, one Cmd+Z undoes it.
10. LPB 8 on one clip, switch clips, reopen the panel: the clip still has LPB 8 and the same columns.
11. Without a clip, with an audio clip, and with nothing selected: the panel says what to do; nothing in Bitwig's log.
12. `?` at the laptop's default panel height: the list fits or scrolls, and a click closes it without changing the grid.
