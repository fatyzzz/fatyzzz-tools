# Changelog

## 0.1.1

- Align to kick grid now puts the kicks exactly on the event's beat grid, to the sample, and leaves files without a clear grid alone.
- Stems dropped together, or from a stems or construction-kit folder, get one shift for the whole group.
- Dragged files and big multi-file drops get the codec gap removed even when the check finishes late; each event is trimmed only once.
- Grid align skips files with tempo changes.
