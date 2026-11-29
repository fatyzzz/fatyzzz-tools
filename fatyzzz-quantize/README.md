# Piano Roll: fatyzzz Quantize

Replaces Bitwig's **Quantize** on notes (key **Q** and the "Quantize" menu entry) with a more flexible one. Bitwig's **Quantize...** dialog (Option+Q) gets extra rows and uses the same quantize on OK.

## What it does differently

- **Keeps note lengths** by default: the whole note moves to the grid.
- **Strength**: 100 % snaps, 50 % moves halfway.
- **Swing**: every second grid line moves later, counted from the clip start. 0 % is straight, 67 % is a triplet shuffle.
- **Catch window**: only notes within this % of half a grid step move, so deliberate pushes and flams can stay. 100 % catches everything.
- **Grids** from 1/1 to 1/64, or the editor's grid. Types: straight, triplet, dotted, quintole and septole.
- **Modes**: Starts, Keep Length; Starts Only, ends stay put; Starts and Ends; Ends Only.
- **Overlap repair**: when two notes of the same pitch run into each other, the earlier one is trimmed. Notes are never deleted and never end up shorter than the "Shortest note" setting.
- **Q on arranger clips** quantizes the notes inside them without opening the editor. Turn this off in Settings to get Bitwig's clip quantize back.

Anything else (audio events, automation, mixed selections, launcher clips) goes to Bitwig's own Quantize, and so does a selection the mod can't handle. Each quantize is one Undo step.

## Quantize... dialog

Bitwig's own dialog, with four extra rows under its controls:

- **Catch Window**, **Mode** and **Fix Overlaps**: the same values as the Inspector block and Q.
- **Dotted**: makes the dialog's Custom grid dotted, since Bitwig's grid types have no dotted one. With Grid Mode on Editor it does nothing.

The rows start from the current values and only change and save them when you press **OK**. Cancel leaves them as they were.

On **OK** with only notes selected, the mod quantizes with the dialog's values: Grid Mode (Editor, or Custom rate and type), Start Amount, End Amount, Shuffle (Bitwig's 100 % is a full triplet shuffle) and Humanize (up to 1/48 beat at 100 %, like Bitwig), plus the rows above. Anything else, or a selection the mod can't plan, goes to Bitwig's own quantize. The rows are not shown when any audio event is selected; audio keeps Bitwig's stock dialog (fatyzzz Audio Quantize adds its own rows to Quantize Audio... instead).

- **End Amount** only matters in the Starts and Ends and Ends Only modes. In the default Keep Length mode the ends follow the starts.
- With **Start Amount and End Amount both at 0**, nothing moves, Humanize included, as in Bitwig.
- **Humanize** never moves a note that starts at or after the clip start to before it, and is capped at half a grid step, so on very fine grids (below about 1/96) the spread is smaller than Bitwig's.

Works with **Global Groove**: the rows sit in its "Quantize" tab; its Groove File and Manual tabs are unchanged. Turn the dialog part off with **Use fatyzzz Quantize in the Quantize... dialog** in Settings.

## Where to find it

- **Note Inspector > fatyzzz Quantize**: grid, type, strength, swing, catch, mode and fix overlaps. Changing a value shows a live preview on the selected notes. **Apply** quantizes. Q uses the same values. Shown for notes only.
- **Commander and Settings > Shortcuts** (category "fatyzzz Quantize"): Quantize, Quantize Starts Only, Quantize Ends, Quantize 50%. Not in the right-click menu, because Q and Quantize... there already use this quantize.
- **Settings > Mods > fatyzzz Quantize**:
  - **Enable Q replacement**, on by default.
  - **Use fatyzzz Quantize in the Quantize... dialog**, on by default.
  - **Quantize clip contents on arranger clips**, on by default.
  - The same quantize values as the Inspector, plus the shortest note length.

Settings are kept between sessions.

## Limits

- Bitwig's playback **Groove** adds its own shuffle on top of what this mod writes.
- Overlap repair only looks at the notes being quantized.
- **Q on arranger clips** uses a grid that starts at the clip's content start, not the project grid. A clip that starts off the grid, or has a content offset, gets its notes quantized to its own grid. Notes outside the clip's visible region are quantized too.
- With the "Editor" grid and no editor grid to read, Q uses 1/16.
- If a quantize fails partway, the mod shows a message and doesn't run Bitwig's Quantize on top. Undo reverts the partial edit.

## Requires

action-menu-composition-framework, piano-roll-framework, notifications-framework, inspector-composition-framework, preferences-composition-framework. The frameworks ship with Patchbay.

Self-test: `fatyzzz-quantize/test/run.sh` (offline, no Bitwig, needs JDK 25).

Build from source: `tools/build.sh fatyzzz-quantize` (see the top-level README).
