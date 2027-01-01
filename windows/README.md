# Neatly for Windows

A WinUI 3 app for writing, finding and organising notes. **Help**, in its menu, explains every feature. It keeps its own encrypted notes, syncs them with the Android app, and can restore that app's backups.

## Installing it

You need the [.NET 10 SDK](https://dotnet.microsoft.com/download) to build it, and the Windows App Runtime to run it. If the runtime is missing, Windows offers it the first time Neatly opens. From this folder:

```
powershell -ExecutionPolicy Bypass -File install.ps1
```

That builds Neatly and puts it in your Start menu. Run it again to update. To uninstall, use Windows' Settings as for any other app. Your notes stay where they are either way.

To run it without installing, use `dotnet run --project Neatly.App`. The commands below are for this folder too.

## Your notes

They're in `%LOCALAPPDATA%\Neatly`. Each note is encrypted with a key that Windows locks to your account, so the files are no use on another PC or after reinstalling Windows. **Use Backups, in Settings, to keep a copy you can open elsewhere.** Neatly can make one every day or week by itself, locked with a password, and keeps the newest seven. Backups work in both apps. They don't contain photos or locked notes.

Restoring a backup adds to what's there. It never removes notes, and restoring the same one twice changes nothing.

## Getting around

| | |
| --- | --- |
| Alt + Left, Alt + Right | Back and forward, as do the arrows at the top and a mouse's side buttons |
| Esc | Close the open note when it covers the list |
| Ctrl + N, Ctrl + Shift + N | New note, new checklist |
| F1 | Help |

Clicking where you already are in the menu, such as **Notes**, closes the open note and shows the list again.

## Quick notes and notes on top

Ctrl + Alt + N opens a small note over whatever app you're in, as long as Neatly is open. Settings has other shortcuts, in case another app uses that one. To keep a note you already have above other windows, choose **Keep on top** in its **⋯** menu.

## Locked notes

Choose **Lock** in a note's **⋯** menu. It moves to **Locked**, which opens with Windows Hello: your face, fingerprint or PIN. Locked notes lock again when you lock the PC, when it sleeps, or five minutes after you leave them. They don't show in searches, links or screenshots, and they don't sync, so locking a note removes it from your other devices.

**Keep the recovery code.** You get it the first time you lock a note. If your Windows PIN is reset, Windows throws away the key that opens these notes, and the code is the only other way in. The key button in **Locked** makes a new one.

They're encrypted a second time with a key that's only in memory while they're open. `Hello.cs` asks Windows Hello to sign some fixed words, and the signature unlocks that key. `NoteStore.Locked.cs` has the rest.

## Checklists

Drag an item by the handle on its left. Its sub-items come along, and **Esc** puts it back. The **⋯** on the right has due dates and the rest.

| In an item | |
| --- | --- |
| Tab, Shift + Tab | Make it a sub-item, or a normal one again |
| Alt + Up, Alt + Down | Move it |
| Ctrl + Enter | Tick it |

Finished items go under **Completed**. The open note's **⋯** menu sorts the list, unticks everything or removes what's completed, and you can undo each of those for a few seconds.

## Finding and organising

The button beside the search box filters by where a note is, its type, label, colour, reminder and links, with or without words in the search box.

To select several notes, Ctrl + click a card, or right-click it and choose **Select**. Shift + click selects everything up to there. You can then pin, colour, label, archive, copy, merge or delete them together.

Type `[[` in a note to link to another one. **Linked from**, at the bottom of a note, lists the notes that link to it. To start from a template, use the arrow beside the new note button. To make your own, open a note's **⋯** menu and choose **Save as a template**. Templates stay on this PC.

**Draw a sketch** and **Share as a picture** are in the **⋯** menu too. Links in a note show a preview of their page. Neatly has to open the page for that, so the website can tell that someone did. Settings can turn previews off. A note with only a link shows the page's picture on its card.

The **⋯** menu also turns a note into a checklist or back, and has **Version history**, for looking at what a note said before and bringing it back. If a note has several photos, right-click one and choose **Make cover photo** to pick the one its card shows.

Right-click a label to change its name, colour or icon. Those sync.

| | |
| --- | --- |
| Ctrl + F | Find in the open note, or search everything when you're not in one |
| Ctrl + H | Find and replace |
| Ctrl + K | Link to a note |
| Ctrl + click, Ctrl + Enter | Open a link |

## Syncing

Open **Sync** in the menu on the left and follow the steps. [The main README](../README.md#syncing-with-your-pc) has them too. Neatly syncs a few seconds after you change something, when you close it, and when another device has something new. With a folder it notices straight away. With Google it looks every 30 seconds and when you come back to the window.

The rules both apps follow are in [`spec/sync.md`](../spec/sync.md).

### Signing in with Google in your own build

Google needs to know which app is asking, and this repository doesn't include that. Without it, the Windows app only offers a folder, and signing in on Android says Google doesn't recognise the app. To set it up, in the [Google Cloud console](https://console.cloud.google.com):

1. Make a project and turn on the Google Drive API.
2. Under **Google Auth Platform**, fill in the app's details and add the scope `https://www.googleapis.com/auth/drive.appdata`. Then publish the app, so that it's **In production**. While it's in testing, people are signed out after 7 days.
3. For Windows, make a client of the type **Desktop app**. Download its JSON file, save it as `Neatly.App/google-client.json` and build again. Git ignores that file.
4. For Android, make a client of the type **Android** in the same project, with the package name `io.github.cubepad.neatly` and the SHA-1 of the key you sign with. There's nothing to download.

Both clients must be in the same project, or the two apps won't see each other's notes.

## Reminders

Use the bell on an open note, then pick a time or type one: "tomorrow 6pm", "in 20 min", "every monday 8am". If the note itself says when, Neatly offers that. **Reminders** in the menu lists them all by day, and the next few are above your notes under Coming up.

A reminder stays on screen until you choose Snooze 10 min, 1 hour or Done, or click it to open the note. It works while Neatly is closed: Windows starts Neatly for a moment when one is due, and nothing runs in between. If the PC was off or asleep, the reminder shows when you next sign in or unlock it. Neatly doesn't wake the PC.

Times and repeats sync, so each device reminds you. Snoozing or finishing a reminder on one device changes it on the others once they sync. Snoozing one that repeats is only for the PC you do it on.

Windows keeps notifications without encrypting them. To leave your note's words out, turn off **Show the note in reminders** in Settings.

For whoever works on this: `Reminding.cs` has the notifications, the scheduled task (called "Neatly reminders", there only while a reminder is waiting) and the run without a window. `NoteStore.Reminders.cs` decides what's due. Notes opened with `--data` only have reminders while the app is open. The `%TEMP%\neatly-away-test` folder is the exception in debug builds, for trying the whole thing without the real notes.

## Settings and layout

**Settings**, at the bottom of the menu, has the Android app's colour themes and your own, light, dark and pure black, how the cards and the open note share the window, text size, what new notes start as, and backups. They're kept on this PC and don't sync.

Drag the space between the list and the note to change their widths. F9 hides the note, so the cards get the whole window and a note opens over them. Esc goes back.

## The code

- `Neatly.Core`: notes, storage (`NoteStore.cs`), searching, links and templates (`Finding.cs`), photos, backups, encryption and merging (`Sync`). No UI.
- `Neatly.Core.Tests`: tests for storage, and comparisons with results recorded from the Android app in `../fixtures`.
- `Neatly.App`: the window. `NoteEditor.cs` is the text editor. It holds Neatly's own text, with markers such as `**` hidden, so saving never converts anything. `SyncRunner.cs` decides when to sync, and `SyncPlace.cs` where.

## How it looks

Neatly's colours and typefaces, on Windows' own controls. `Themes.cs` works out each theme's colours from the same hues as the Android app's `Palettes.kt` and recolours the brushes in `Theme.xaml`. If you add a brush there, add it to `Themes.cs` too. The fonts come straight from the Android app's folder. Corners, icons and controls are standard WinUI: use `ControlCornerRadius` and `OverlayCornerRadius` rather than numbers, and leave Material shapes to Android.

Notes behave like sheets of paper: a card rises under the pointer, slides to its new place when the list changes, and opens out into the page. `MainWindow.Motion.cs` says what moves and when, and `Motion.cs` says how. Use its helpers and its three durations rather than new ones, so everything feels alike. With Animation effects turned off in Windows' settings, things fade instead of moving.

`CardPanel.cs` lays the cards out in columns, each as tall as it needs to be, so photos keep their own shape. Windows' own panels would crop them or leave gaps. It has no way to skip cards that are out of sight, so the window gives it a few dozen and adds more as you scroll.

Two things Windows gets wrong, so avoid them. Joining a list card to something else with a `ConnectedAnimation` crashes if the list then changes. And an `OpacityTransition` on something that a visual state changes can leave it on the screen after the state has gone.

To see every screen in light and dark with made-up notes:

```
dotnet run --project Neatly.App -- --pictures pictures
```

Add `screens`, `remind`, `find`, `themes`, `more`, `locked` or `film` to the end for only some of them. The film is a few frames of each animation.

## Testing

```
dotnet test Neatly.Core.Tests
dotnet run --project Neatly.App -- --check ../fixtures/backup.json report.txt
dotnet run --project Neatly.App -- --check sync report.txt
dotnet run --project Neatly.App -- --check google report.txt
```

The last three drive the real window with temporary notes and write what they found to `report.txt`. The `sync` one covers photos and syncing with a folder, and the `google` one covers signing in and syncing with a pretend Google. Both save pictures of the window beside the report. The first takes a minute or two: add `everyday`, `reminders`, `finding`, `moving`, `more`, `small`, `locked` or `large` to the end for a part of it, and two can run at the same time. Windows Hello can't be tested this way, so a stand-in answers for it. To try the app without touching your own notes, add `-- --data <folder>`. The other options are only in debug builds.

Released builds are trimmed, which can break things that work in debug. To run the check on a trimmed build:

```
dotnet publish Neatly.App -c Release -r win-x64 --self-contained -p:PublishProfile= -p:WithChecks=true -o out/checked
out/checked/Neatly.exe --check ../fixtures/backup.json report.txt
```

If you change the note format on Android, run `SharedFixturesTest` with `NEATLY_UPDATE_FIXTURES=1`, then update `Neatly.Core` until its tests pass.
