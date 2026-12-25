# Neatly for Windows (editor prototype)

A WinUI 3 window that opens a Neatly backup, edits its notes and saves a copy.

- `Neatly.Core`: the note format, backup files and encryption. No UI.
- `Neatly.Core.Tests`: compares Core with results recorded from the Android app in `../fixtures`.
- `Neatly.App`: the window. `NoteEditor.cs` is the text editor.

The text box holds Neatly's own text, with markers such as `**` hidden, so saving never converts anything.

Run these from this folder:

```
dotnet run --project Neatly.App
dotnet test Neatly.Core.Tests
dotnet run --project Neatly.App -- --check ../fixtures/backup.json report.txt
```

The last one drives the real text box and writes what it found to `report.txt` (debug builds only).

If you change the note format on Android, run `SharedFixturesTest` with `NEATLY_UPDATE_FIXTURES=1`, then update `Neatly.Core` until its tests pass.
