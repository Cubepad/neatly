# Neatly for Windows

A WinUI 3 app for writing, finding and organising notes. It keeps its own encrypted notes and can restore backups from the Android app. The two don't sync yet: the engine is built (`Neatly.Core/Sync`, rules in [`spec/sync.md`](../spec/sync.md)), but there's no way to turn it on.

```
dotnet run --project Neatly.App
```

Run it, and the commands below, from this folder.

## Your notes

They're in `%LOCALAPPDATA%\Neatly`. Each note is encrypted with a key that Windows locks to your account, so the files are no use on another PC or after reinstalling Windows. **Use Back up notes to keep a copy you can open elsewhere.** Backups work in both apps.

Restoring a backup adds to what's there. It never removes notes, and restoring the same one twice changes nothing.

## Not here yet

Reminders, due dates, photos and locked notes. Reminders and due dates in a backup are kept, but Windows doesn't show them. Backups don't contain photos or locked notes.

## The code

- `Neatly.Core`: notes, storage (`NoteStore.cs`), backups and encryption. No UI.
- `Neatly.Core.Tests`: tests for storage, and comparisons with results recorded from the Android app in `../fixtures`.
- `Neatly.App`: the window. `NoteEditor.cs` is the text editor. It holds Neatly's own text, with markers such as `**` hidden, so saving never converts anything.

## Testing

```
dotnet test Neatly.Core.Tests
dotnet run --project Neatly.App -- --check ../fixtures/backup.json report.txt
```

The second drives the real window with temporary notes and writes what it found to `report.txt`. To try the app without touching your own notes, add `-- --data <folder>`. Both options are only in debug builds.

Released builds are trimmed, which can break things that work in debug. To run the check on a trimmed build:

```
dotnet publish Neatly.App -c Debug -r win-x64 --self-contained -p:PublishTrimmed=true -p:PublishProfile= -o out
out/Neatly.exe --check ../fixtures/backup.json report.txt
```

If you change the note format on Android, run `SharedFixturesTest` with `NEATLY_UPDATE_FIXTURES=1`, then update `Neatly.Core` until its tests pass.
