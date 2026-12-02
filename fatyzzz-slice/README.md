# fatyzzz Stretch

**F-Beats**, a time-stretch mode for drums and loops, in Bitwig's own Stretch mode menu (with fatyzzz Engine). Also
takes the clicks and thumps out of Bitwig's **Slice** mode, adds a **Transient Envelope** and **Slice to Events with
Fades**, and gives new audio a stretch mode and Slice tail by sound type. Playback only: the project is not changed.

## F-Beats

**F-Beats** is a time-stretch mode for drums and loops. Select an audio event or clip and pick **F-Beats** in the
Inspector's **Mode** menu (it sits right after the granular modes). Imported drum loops get it on their own (see
"Stretch mode for new audio").

It needs the **fatyzzz Engine** mod (`fatyzzz-engine`, 0.1.6 or newer), which carries the native part that renders
it. This mod adds the menu item and its name, and only while the engine reports F-Beats as running. Without it, or
on a system or Bitwig build it does not cover, the menu is stock and everything else in this mod works as before.

- Every hit plays its attack untouched, at the right time (it follows the event's onsets, like Slice).
- The low end (below 180 Hz) is never smeared: it is one continuous signal, shortened or lengthened by whole periods
  where the splice is least audible, so kicks and bass keep their body and pitch.
- Mids and highs are stretched between the hits by a phase vocoder that keeps tonal partials and fills long stretches
  with shaped noise instead of metallic ringing.

**Reverse** works: each slice is stretched forward and then played backwards. After a jump a reversed clip needs a
moment (a few ms of silence) before the first slice.

**CPU:** about 1 to 2 % of one core per playing stereo clip on Apple M-series. Not measured on an x86-64 CPU yet.

**Range:** stretch and pitch each between 1/4x and 4x. Outside that the clip plays repitched instead of stretched.

**Platforms:** macOS Apple Silicon is tested live. Intel Macs, Windows x64 and Linux x64 are included and checked
against the engine files of Bitwig 6.1 to 6.1.10, but not run in a live Bitwig yet (see fatyzzz Engine's README).

**Notifications:** when a project has F-Beats clips while F-Beats is not running, a Bitwig notification says so once
per opened project: the clips play Bitwig's Stretch HD 24 until fatyzzz Engine works.

**Without the mods:** F-Beats is saved as Bitwig's own hidden mode *Stretch HD 24 bands*. A project opened without
them plays that stock mode: it sounds different, nothing breaks. With them on, every clip in that hidden mode is
F-Beats.

## Slice declick: how it works

Slice mode plays every slice unstretched from its onset and switches to the next slice at the next slot. When the tempo doesn't match the file, a slice is either cut while it still sounds (sped up) or runs out before the next one (slowed down). Both are hard edges, and a short fixed fade cuts a kick's low end mid-cycle, which thumps.

This mod plans each join from the audio's low end:

- **Seamless joins are left alone.** If the tempo matches, nothing changes.
- **Cut, sped up:** the outgoing slice fades out over part of a cycle of its low end, ending right at the switch.
- **Gap, slowed down, tail None:** the tail fades out over its low-end cycle, ending on a zero crossing before its audio runs out. No abrupt end to a kick tail.
- **No fade-in on the attack.** The next slice starts at full gain, so drum hits stay sharp. Only a slice that starts far from zero gets a tiny ramp, and a slice that starts inside a held note, such as a bass line, gets a short fade-in.
- **Loop fill, Grain or Ping-pong, slowed down:** the engine's fill stays at full gain and fades out just before the switch, where the next hit masks it.
- **No low end**, such as hats and snares: every fade-out is 2 ms, so hats stay crisp.
- **Transient Envelope** (0 to 100, 100 is off): every slice decays to silence over the rest of its length, keeping the first 5 ms, as in Ableton's Beats mode.

The file is decoded once in the background. Until then, the first play after loading uses a safe 5 ms fade-out.

**Slice to Events with Fades** (right-click on audio events) does the same on real events: one RAW event per slice, each cut moved back to the low-end zero crossing just before the onset, with Bitwig's own event fades sized as above. Seamless joins get no fade. One undo step.

## Settings

Settings > Mods > fatyzzz Stretch. The values are global; there is no per-clip block in the Inspector.

- **Slice declick**: Off, Auto (default), Fixed.
- **Fixed fade (ms)**: the fade-out length in Fixed mode.
- **Max fade (ms)**: the longest Auto fade, 20 ms by default.
- **Transient envelope**: 100 is off, the default.
- **Tail for new audio**: Auto (default), Bitwig default, None, Grain, Ping-pong. See below.
- **Debug log**: logs every planned envelope and every part of Slice to Events.
- **fatyzzz stretch for new audio** (Settings > Behavior > Defaults, under Bitwig's *Import / processing stretch mode*): Off, Auto (default), then one dropdown per sound type. See below.

Bitwig's own Slice **Tail** setting in the Inspector is the same idea as Ableton's Transient Loop Mode: None is Off, Grain is close to Loop Forward, Ping-pong is Loop Back-and-Forth. **Preserve** is Bitwig's Slice division.

## Tail for new audio

Sets the Slice tail of audio as it is imported or dragged in from the browser or Finder. The tail is saved with the event and used whenever it is switched to Slice. Recording, copy and paste, duplicating and opening a project are not affected, so **events that already exist are never changed**. The change is part of the import's undo step.

- **Auto** picks per file from its length, hits, low end and decay:
  - Loops with clear hits (drums, stabs, plucked bass lines) and noisy grooves such as brushes and shakers: **Ping-pong**.
  - Loops without clear hits but with a strong low end, such as a held bass line: **Ping-pong**, so the sub keeps its phase.
  - Other loops without clear hits (pads, vocal phrases, drones, FX): **Grain**.
  - Ringing one-shots with a low body (kicks, 808s, bass): **Ping-pong**.
  - Other long ringing one-shots, held notes and soft sung words: **Grain**.
  - Short dry hits (hats, snares, percs, dry kicks): **None**.
- **Beats+** is gone (it was a tail of the old fatyzzz Beats+ Slice mod): drum loops get Ping-pong, which is what those clips played without that mod. A saved Beats+ setting reads as Ping-pong.
- **Bitwig default** is Ping-pong for everything.
- **Stems** are left out of Auto: files from a stem separation (Separate Stems, Demucs or Spleeter folders), or files of 30 s or more not named as loops that have a stem name (drums, vocals, bass, instrumental, stem...) and a same-length WAV/AIFF beside them, or of 60 s or more with one. They keep Bitwig's tail and play in Elastique Pro unless they came in RAW. A fixed Tail setting still applies to stems.
- If the analysis takes longer than 200 ms, the pick is written when it's done, added to the import's undo step while that is still the latest one, else as its own small undo step, "Slice Tail for New Audio", and only if you haven't changed the tail meanwhile. A dragged file gets the late pick on the dropped event; in big multi-file drops it is written before Bitwig places the events, inside the drop's undo step. Files the decoder can't read keep Bitwig's default.
- Two or three log lines for one drop are normal: Bitwig can convert a dragged file more than once.

## Stretch mode for new audio

Bitwig gives every imported file the one *Import / processing stretch mode*. With *fatyzzz stretch for new audio* on Auto, each file you add gets the mode of its sound type instead:

| Type | Default | Which files |
|---|---|---|
| Songs | Elastique Pro | 60 s or longer, not named a loop, not a stem |
| Stems | Elastique Pro | stem separation output, a Stems or Construction Kit folder, a stem name with same-length files beside it |
| Drum loops | F-Beats | loops with clear hits or a noisy groove, unless the hits are played notes |
| Melodic loops & vocals | Elastique Pro | other loops: bass and 808 lines, synths, pads, chords, guitars, vocal loops, and short vocal or melodic phrases of 1 or 2 bars |
| One-shots | RAW | hits, FX, chops, an 808 note, a single chord |

- Each type has a dropdown: Bitwig default (leave the event as Bitwig made it), RAW, Repitch, Slice, Stretch, Stretch HD, Elastique, Elastique Pro, Elastique Eco, F-Beats.
- **F-Beats** is this mod's own mode (above). It is used only while fatyzzz Engine is installed and running in the audio engine; otherwise a type set to F-Beats gets Slice, so without it drum loops are Slice as before. A dropdown you already changed keeps its choice.
- The type comes from the same analysis as *Tail for new audio*, so the two always agree: a drum loop gets F-Beats or Slice and its Auto tail, a melodic loop isn't sliced.
- A short vocal or melodic loop (from about 1.3 s, no tempo in its name needed) counts as a loop when it is voiced, held, has two or more syllables or hits and still sounds at its end; a one-shot decays away. On the test corpus no drum one-shot becomes a loop.
- On a test corpus of 2926 files the type is right for about 86 %. Vocals and pads have no type of their own: they sound like synth lines to the analysis.
- Only new audio, as for the tail: existing events, opened projects, duplicates and pastes are never changed. The mode is changed only while the event still has Bitwig's import mode, so a caller that chose its own mode keeps it. A late pick goes into the import's undo step.
- With the setting Off, everything is as before.

## Limits

- Slices, tail fill and loop points are made in Bitwig's native audio engine, which this mod can't change. So there is no true crossfade in playback and no zero-crossing control of Grain and Ping-pong loops.
- Events on one lane can't overlap, so Slice to Events can't crossfade either; it uses the tail fade instead.
- The tempo map is read as project beats, exact at a constant tempo.
- Grid divisions are taken from content beat 0.
- Reversed events are left alone. Files over 10 minutes aren't analysed and get 5 ms fades.
- After a file is decoded, the better fades apply when Bitwig rebuilds the event's playback data, on an edit or replay.

## Requires

fatyzzz-engine 0.1.6 or newer (the native part of F-Beats), action-menu-composition-framework, notifications-framework, preferences-composition-framework. The frameworks ship with Patchbay.

Self-test: `fatyzzz-slice/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-slice` (see the top-level README).
