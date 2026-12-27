# Neatly for Windows

A WinUI 3 app for writing, finding and organising notes. It keeps its own encrypted notes, syncs them with the Android app, and can restore that app's backups.

## Installing it

You need the [.NET 10 SDK](https://dotnet.microsoft.com/download) to build it, and the Windows App Runtime to run it. If the runtime is missing, Windows offers it the first time Neatly opens. From this folder:

```
powershell -ExecutionPolicy Bypass -File install.ps1
```

That builds Neatly and puts it in your Start menu. Run it again to update. To uninstall, use Windows' Settings as for any other app. Your notes stay where they are either way.

To run it without installing, use `dotnet run --project Neatly.App`. The commands below are for this folder too.

## Your notes

They're in `%LOCALAPPDATA%\Neatly`. Each note is encrypted with a key that Windows locks to your account, so the files are no use on another PC or after reinstalling Windows. **Use Back up notes, in Settings, to keep a copy you can open elsewhere.** Backups work in both apps.

Restoring a backup adds to what's there. It never removes notes, and restoring the same one twice changes nothing.

## Syncing

Open **Sync** in the menu on the left and follow the steps. [The main README](../README.md#syncing-with-your-pc) has them too. Neatly syncs a few seconds after you change something, when another device's files arrive, and when you close it.

The rules both apps follow are in [`spec/sync.md`](../spec/sync.md).

## Settings and layout

**Settings**, at the bottom of the menu, has the Android app's colour themes, light, dark and pure black, how the cards and the open note share the window, text size, what new notes start as, and backups. They're kept on this PC and don't sync.

Drag the space between the list and the note to change their widths. F9 hides the note, so the cards get the whole window and a note opens over them. Esc goes back.

## Not here yet

Reminders, due dates and locked notes. Reminders and due dates are kept and synced, but Windows doesn't show them. Locked notes never leave the device where they were locked. Backups don't contain photos or locked notes.

## The code

- `Neatly.Core`: notes, storage (`NoteStore.cs`), photos, backups, encryption and merging (`Sync`). No UI.
- `Neatly.Core.Tests`: tests for storage, and comparisons with results recorded from the Android app in `../fixtures`.
- `Neatly.App`: the window. `NoteEditor.cs` is the text editor. It holds Neatly's own text, with markers such as `**` hidden, so saving never converts anything. `SyncRunner.cs` decides when to sync.

## How it looks

Neatly's colours and typefaces, on Windows' own controls. `Themes.cs` works out each theme's colours from the same hues as the Android app's `Palettes.kt` and recolours the brushes in `Theme.xaml`. If you add a brush there, add it to `Themes.cs` too. The fonts come straight from the Android app's folder. Corners, icons and controls are standard WinUI: use `ControlCornerRadius` and `OverlayCornerRadius` rather than numbers, and leave Material shapes to Android.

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

The last two drive the real window with temporary notes and write what they found to `report.txt`. The `sync` one covers photos and syncing, and saves pictures of the window beside the report. To try the app without touching your own notes, add `-- --data <folder>`. The other options are only in debug builds.

Released builds are trimmed, which can break things that work in debug. To run the check on a trimmed build:

```
dotnet publish Neatly.App -c Release -r win-x64 --self-contained -p:PublishProfile= -p:WithChecks=true -o out/checked
out/checked/Neatly.exe --check ../fixtures/backup.json report.txt
```

If you change the note format on Android, run `SharedFixturesTest` with `NEATLY_UPDATE_FIXTURES=1`, then update `Neatly.Core` until its tests pass.
