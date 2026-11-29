# Changelog

## 0.1.1

- Tempo maps: files of 30 s or more get their tempo sections, jumps and ramps logged. With the new *Tempo changes: Warp markers* setting, files with several sections get warp markers so every beat lands on the grid.
- Tempo changes markers: one undo step with the import.
- Long files (over 40 s) are analysed from three short excerpts, so a 4-minute MP3 takes about 150 ms.
- A result that comes after the import's 300 ms is still applied to the imported events, in the import's undo step where possible.
- Reads the BPM from the names of the file's folders, up to three levels up.
- Stems dropped together get one tempo, taken from the tag or name most of them carry.
