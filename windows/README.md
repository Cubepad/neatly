# Neatly for Windows

A WinUI 3 app for writing, finding and organising notes. It keeps its own encrypted notes, syncs them with the Android app, and can restore that app's backups.

```
dotnet run --project Neatly.App
```

Run it, and the commands below, from this folder.

## Your notes

They're in `%LOCALAPPDATA%\Neatly`. Each note is encrypted with a key that Windows locks to your account, so the files are no use on another PC or after reinstalling Windows. **Use Back up notes to keep a copy you can open elsewhere.** Backups work in both apps.

Restoring a backup adds to what's there. It never removes notes, and restoring the same one twice changes nothing.

## Syncing

Open **Sync** in the menu on the left and follow the steps. [The main README](../README.md#syncing-with-your-pc) has them too. Neatly syncs a few seconds after you change something, when another device's files arrive, and when you close it.

The rules both apps follow are in [`spec/sync.md`](../spec/sync.md).

## Not here yet

Reminders, due dates and locked notes. Reminders and due dates are kept and synced, but Windows doesn't show them. Locked notes never leave the device where they were locked. Backups don't contain photos or locked notes.

## The code

- `Neatly.Core`: notes, storage (`NoteStore.cs`), photos, backups, encryption and merging (`Sync`). No UI.
- `Neatly.Core.Tests`: tests for storage, and comparisons with results recorded from the Android app in `../fixtures`.
- `Neatly.App`: the window. `NoteEditor.cs` is the text editor. It holds Neatly's own text, with markers such as `**` hidden, so saving never converts anything. `SyncRunner.cs` decides when to sync.

## How it looks

Neatly's colours and typefaces, on Windows' own controls. `Theme.xaml` has the colours, which match the Android app's default theme, and the fonts come straight from the Android app's folder. Corners, icons and controls are standard WinUI: use `ControlCornerRadius` and `OverlayCornerRadius` rather than numbers, and leave Material shapes to Android.

To see every screen in light and dark with made-up notes:

```
dotnet run --project Neatly.App -- --pictures pictures
```

## Testing

```
dotnet test Neatly.Core.Tests
dotnet run --project Neatly.App -- --check ../fixtures/backup.json report.txt
dotnet run --project Neatly.App -- --check sync report.txt
```

The last two drive the real window with temporary notes and write what they found to `report.txt`. The `sync` one covers photos and syncing, and saves pictures of the window beside the report. To try the app without touching your own notes, add `-- --data <folder>`. These options are only in debug builds.

Released builds are trimmed, which can break things that work in debug. To run the check on a trimmed build:

```
dotnet publish Neatly.App -c Debug -r win-x64 --self-contained -p:PublishTrimmed=true -p:PublishProfile= -o out
out/Neatly.exe --check ../fixtures/backup.json report.txt
```

If you change the note format on Android, run `SharedFixturesTest` with `NEATLY_UPDATE_FIXTURES=1`, then update `Neatly.Core` until its tests pass.
