# Other: fatyzzz Devtools

**Experimental, for mod developers only.** Normal users do not need it.

A local command channel so a script (or a coding agent) can drive a running Bitwig Studio 6.1.7 (macOS) for
automated live tests of mods, with nobody at the keyboard.

## Safety model: read this first

- **Off by default.** The mod does nothing unless the file `/tmp/fatyzzz-dev/enabled` exists. Remove it and the
  channel is off again within 200 ms. Commands written while it is off are skipped, never replayed later.
- **Files only, no network.** Commands are read from `/tmp/fatyzzz-dev/cmd.jsonl` and results appended to
  `/tmp/fatyzzz-dev/out.jsonl`. The mod opens no socket of its own and does not start any Bitwig server (see
  "How `agent` works" below).
- **Ownership checks.** The folder, `enabled`, `cmd.jsonl` and `out.jsonl` must be owned by the user Bitwig runs
  as. The folder must be a real folder, and `cmd.jsonl` and `out.jsonl` plain files, never symlinks. If a check
  fails the channel stays off.
- **What this means:** while `enabled` exists, **any local process running as your user can drive Bitwig**: open,
  close and save projects, run any action, insert files, change object properties, send synthetic mouse and key
  input, read the log and take screenshots. Other users on the machine cannot. Switch it off
  (`python3 fatyzzz-devtools/drive.py --disable`, or delete the file) whenever you are not testing.

## Using it

Paths are relative to the repo root.

```sh
D=fatyzzz-devtools/drive.py
python3 $D --enable                      # once; then give the poller a second
python3 $D ping
python3 $D list_actions filter=bounce    # -> [{id, name}, ...]
python3 $D run_action id=play_from_start
python3 $D open_project path=/abs/path/My.bwproject
python3 $D save
python3 $D --timeout 150 save_as path=/tmp/test/Chords.bwproject
python3 $D notes                         # clips of the selected notes
python3 $D notes track=Bass              # or track=0 (0-based index)
python3 $D agent focus                   # any agent-debug command, see below
python3 $D --timeout 60 agent screenshot
python3 $D --disable                     # switch it off again
```

Protocol: one JSON object per line in `cmd.jsonl`, `{"id": ..., "op": "...", "args": {...}}`. Each result is a line
in `out.jsonl`: `{"id": ..., "ok": true, "result": ..., "ms": n}` or `{"id": ..., "ok": false, "error": "...", "ms": n}`.
`drive.py` appends a command with a fresh id, waits for the matching result, prints it and exits 0 (ok),
1 (error reply) or 2 (timeout, or the channel is off).

Self-test (offline, no Bitwig, needs JDK 25): `fatyzzz-devtools/test/run.sh`.

## Ops

| op | args | what it does |
|---|---|---|
| `ping` | | `{"pong": true}`, proves the poller is alive |
| `log` | `msg` | writes `msg` to the Bitwig log |
| `list_actions` | `filter` (optional, substring of id or name) | every registered action, `[{id, name}]` |
| `run_action` | `id` | runs an action the way a key press on the focused widget would |
| `open_project` | `path` (absolute) | opens a project |
| `save` | | saves the open project. An untitled project opens the save panel: use `save_as` instead |
| `save_as` | `path` (absolute, ends in `.bwproject`) | saves without a dialog. Refused unless the folder exists and the path is under `/tmp/` or `~/Projects/` (also after symlinks), with no `..` and not a symlink. Bitwig's project-folder layout applies: `/tmp/x/A.bwproject` lands in `/tmp/x/A/A.bwproject`, which is the path it replies with |
| `notes` | `track` (optional: name or 0-based index) | notes of the clips holding the selected notes, or of every note clip on `track`: `[{track?, clip_id, notes: [{pitch, start, length, velocity, selected}]}]`, times in beats |
| `insert_file` | `path` (several: `a\|b\|c`), `track`, `beat` (default 0), `new_track` (optional) | inserts audio or MIDI files the way a drop from the browser does, on a track at a beat, or as a new track after it |
| `agent` | `cmd`, `args` (object) | any command of Bitwig's own agent-debug command table |

### How `agent` works

Bitwig Studio contains a debugging command table called agent-debug. In stock Bitwig it is served by Bitwig's
built-in local command server, and only when Bitwig is started with a special launch flag; without the flag the
agent-debug service is not registered on that server at all. This mod does not use that server and does not start
or register it: it builds the same command table inside the Bitwig process and calls it directly from its own
thread, so no port is opened for it. Each command runs on Bitwig's UI thread with a 20 s limit.

Commands include `ping`, `log`, `focus`, `inspector`, `timeline`, `tree`, `find`, `actions`, `document`,
`find_object`, `screenshot`, `inventory`, `select`, `invoke`, `open`, `close`, `set`, `undo`, `redo`, `play_note`,
`insert_device`, synthetic input (`move`, `click`, `drag`, `key`, `type`, `scroll`), `quit` and memory tools.
Bad arguments come back as errors that say what to give.

Examples for audio events: `agent find_object class=audio_note` lists them, `agent document id=<id> depth=1
values=all` shows their properties (stretch mode is `warp_mode`, tail is `warp_tail_mode` on the event's
`content_timeline` child), and `agent set id=<id> member=warp_tail_mode value=grain` changes one.

## Limits

- Only tested with Bitwig Studio 6.1.7 on macOS.
- Requires piano-roll-framework 0.2.0-dev.1 or later (for `notes`).
- One command at a time. A command that blocks the UI thread for more than 20 s comes back as an error.
- A command line over 1 MB is never read.
- The agent-debug layer keeps its own session record (`agent-debug-session.jsonl` in Bitwig's settings folder);
  building the table may create it.
- Exporting audio opens a dialog and is not automated.
