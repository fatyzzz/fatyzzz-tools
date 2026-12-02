# Audio Editor: fatyzzz Audio Quantize

Replaces what Bitwig's **Quantize Audio** does: the OK of the "Quantize Audio..." dialog and **Quantize Audio Again**, on audio events in the clip editor and on audio clips in the arranger. Same menu entries, same single Undo step ("Quantize Audio"). By default it works with warp markers and nothing is sliced or moved; the Slice method splits events instead.

Bitwig's plain **Quantize...** and Q on audio stay stock: they move whole events.

## What it does differently

- **Bitwig's grid and dialog.** Grid lines, swing included, come from Bitwig's quantize grid. The dialog's **amount** sets how far hits move, **humanize** adds the same small random offset per grid line on every run, and **sensitivity** and **keep existing beat markers** work as in Bitwig.
- **Only strong hits are moved.** Onsets must pass Bitwig's sensitivity and **Min onset strength**. Ghost notes and bleed ride along between markers.
- **Every strong hit is pinned**, also the ones already on the grid or outside the catch window, so nothing in between drifts.
- **Catch window**: only hits within this % of half the gap around a grid line move. Events in Slice warp mode catch every hit.
- **Best hit per line**: closeness and strength both count, so a loud hit just off the line beats a quiet one right on it.
- **Matching**: Nearest gives each line its best hit and leaves the rest alone. Smart (DP), the default, keeps the order of hits and may send a second hit to the next free line when that is close enough.
- **Dead zone** (0 ms is off): hits this close to their line aren't touched. **Max move**: no hit moves farther than this.
- **Flams stay together**: hits within 1/64 beat move as one, led by the strongest.
- **Protect attacks**: extra markers just before and after each hit move with it, so the attack shifts and the decay stretches.
- **Max stretch**: no segment gets longer or shorter than this ratio (150 % is x1.5). Events in Slice warp mode get no attack markers and no stretch limit, since Slice playback never stretches.
- **Phase-locked multitrack**: with several events selected, for example multi-mic drums, one warp map from the event with the most strong hits is applied to all of them over the range they share.
- **Warp mode for RAW events**: RAW ignores markers, so the mode has to change. **Auto**, the default, analyses the audio and picks F-Beats for percussive or chopped material (drum loops, percussion, one-shots, vocal chops, stabs) and Elastique Pro for sustained material (sung phrases, pads, strings, held notes). F-Beats needs **fatyzzz Engine** installed and running (the mode itself is offered by fatyzzz Stretch); without it the pick is Slice with a Ping-pong tail. Stems (the same rule as fatyzzz Slice) always get Elastique Pro. The pick is logged. Other choices: **Slice** (with Ping-pong tail), **F-Beats** (Slice when the F-Beats mod is not running), **Bitwig default** (Bitwig's "Import / processing stretch mode" setting), **Elastique Pro**, **Stretch**, **Repitch**. Events already in Slice, Stretch and so on keep their mode.
- **Fresh events** with fewer than two warp markers get markers at the content start and end first, then are quantized.
- **Method: Slice** instead of Warp: each event is split at its strong hits and every slice moves to its matched grid line. A slice ends where the next one starts or where its own audio ends, so nothing overlaps and no slice plays into the next hit. Every cut gets short fades (Slice fades, 2 ms by default). Slices shorter than 10 ms are not made.

## Quantize Audio... dialog

Right-click on selected audio events > Quantize > **Quantize Audio...**. It has no default shortcut; bind "Quantize Audio..." in Settings > Shortcuts if you want one. Bitwig's own controls stay as they are. To the right of them the mod adds an **Audio Quantize** section:

- **Method**: Warp or Slice. **Matching**: Nearest or Smart (DP).
- **Catch Window** and **Slice Fades**, 0 to 20 ms, greyed out unless Method is Slice.

These are the same values as in Settings > Mods; they only change and save when you press **OK**. Cancel leaves them as they were. Everything else is only in Settings > Mods. With the mod off the section is not shown.

## Extract Groove from Audio

A top-level item in the right-click menu of audio clips and audio events, in the arranger, launcher and clip editor. The selected events' strong hits become a groove: strength becomes velocity, the loop covers whole 4/4 bars up to the last hit (at most 64 beats), and the base is the editor grid's nearest of 1/4, 1/8, 1/8T, 1/16, 1/16T, 1/32. Without an editor grid, as in clip menus, the base is picked from the audio and the message says "(from the audio)".

It is saved as an Ableton `.agr` file to `~/Desktop/Grooves/Custom/<audio file name>.agr`, or `~/Grooves/Custom` without a Desktop folder. Extracting again from the same audio file overwrites it; a different file with the same name gets " 2", " 3" and so on. Files the mod didn't write are never overwritten. With Global Groove installed, the groove is loaded into its list and selected. Without it, the message shows the path to load it by hand.

To slice at transients, use Bitwig's own **Slice in Place** with mode **Onset**; with fatyzzz Transients installed, it uses its transients.

## Behaviour

Events the mod can't handle, such as reversed ones, are skipped and listed in a message; the rest of the selection is still quantized. If none can be handled, or the mod is off, Bitwig's own Quantize Audio runs. If nothing needs to move, a message says so.

## Settings

Settings > Mods > **fatyzzz Audio Quantize**:

| Setting | Default |
|---|---|
| Use fatyzzz audio quantize | on |
| Strength, multiplied by the dialog amount | 100 % |
| Catch window | 80 % |
| Min onset strength | 25 % |
| Protect attacks | on |
| Max stretch | 150 % |
| Phase-lock multitrack selection | on |
| Matching | Smart |
| Dead zone | 0 ms |
| Max move | 0, off |
| Keep flams together | on |
| Method | Warp |
| Warp mode for RAW events | Auto |
| Slice fades | 2 ms, 0 to 20 |

## Requires

action-menu-composition-framework, notifications-framework, preferences-composition-framework. The frameworks ship with Patchbay.

Self-test: `fatyzzz-audio-quantize/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-audio-quantize` (see the top-level README).
