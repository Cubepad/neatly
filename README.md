# Neatly

A private notes app for Android and Windows. Notes, checklists, photos and reminders live in one place, encrypted on your devices. Sync them between your phone and PC for free, or keep them on one device and never sign in to anything.

![Neatly on a phone and on a Windows PC, with note cards lifting off both screens](docs/images/neatly-portfolio.webp)

[What it does](#what-it-does) · [Android](#on-android) · [Windows](#on-windows) · [Privacy](#your-privacy) · [Syncing](#syncing-with-your-pc) · [Backups](#backing-up-your-notes) · [Installing](#installing) · [The code](#the-code)

## What it does

Each app is built for its own system, rather than one app stretched over both. These work in either one:

**Write it down**
- Format notes with headings, bold, italic, underline, highlights, lists, quotes and code.
- Make checklists with sub-items, due dates and a progress bar. Drag to reorder, and turn a note into a checklist or back.
- Add photos and sketches.
- Paste a web address to get a preview of the page, in the note and on its card.
- Type `[[` to link to another note, and see which notes link back.
- Start from a template, or save your own.
- Look through a note's earlier versions and bring one back.

**Remember it**
- Set reminders in plain words: "tomorrow 6pm", "in 20 min", "every monday 8am".
- Write "Call Sam tomorrow at 6" in a note and Neatly offers the reminder for you.
- See what's coming up above your notes.

**Find it again**
- Organise with colours, pins and labels. Each label can have its own colour and icon.
- Search everything, and filter by type, label, colour, reminder or links.
- Find and replace inside a note.
- Select several notes to label, archive or combine them.

**Make it yours**
- Pick a colour theme or make your own, in light, dark or pure black.

![Six phones fanned out like paint swatches, each showing Neatly in a different colour theme](docs/images/neatly-themes.png)

## On Android

![A phone lying at an angle, with note cards lifting off its screen](docs/images/neatly-cards.png)

- **Home screen widgets** for one note, your list of notes, today's plan or a quick-note button.
- **Quick ways in:** a Quick Settings tile, app shortcuts, and sharing from other apps.
- **Dictation**, and photos straight from the camera.
- **Notes in your notifications**, to keep one in sight.
- **Colours from your wallpaper**, if you'd like Neatly to match your phone.
- **App lock**, and a setting that blocks screenshots.
- **Tablets** show your list and note side by side.

It's made with Material 3 Expressive.

## On Windows

![Neatly for Windows, one half in the light theme and the other in the dark theme](docs/images/neatly-windows.png)

- **Quick notes over any app.** Press Ctrl + Alt + N while Neatly is open.
- **Keep on top** holds a note above your other windows while you work.
- **Reminders while Neatly is closed.** Nothing runs in the background in between.
- **Room to work.** Resize the list and the note, or press F9 to give your cards the whole window.
- **Windows Hello** opens your locked notes with your face, fingerprint or PIN.

It's a native WinUI 3 app, with Windows' own controls. [Neatly for Windows](windows/README.md) has more about it.

## Your privacy

- **No ads or tracking, and no Neatly account.** Your notes stay on your devices unless you share them, sync them or back them up.
- **Encrypted.** Your notes and photos are encrypted on each device, and again with your sync password before they sync.
- **Locked notes.** Put sensitive notes behind your fingerprint, face or screen lock on Android, or Windows Hello on a PC. They never sync.
- **Rarely online.** Neatly goes online to sync, if you've turned that on, and to fetch link previews. Previews contact the linked website, and you can turn them off in Settings.

Before you lock a note, know how you could lose it. On Android, removing your phone's screen lock makes locked notes unreadable for good. On Windows, keep the recovery code you're given: it's the only way back in if your PIN is reset.

The [privacy policy](PRIVACY.md) has the details.

## Syncing with your PC

Syncing is free, and there's no Neatly server. Pick one of these and use it on all of your devices.

![The same note, with a photo of a lake, open in Neatly on a Windows PC and on a phone](docs/images/neatly-sync.png)

**With your Google account**

1. On one device, open **Sync** in Neatly (on Android it's in Settings), choose **Sign in with Google** and make a sync password.
2. Do the same on your other devices, with the same Google account and sync password.

Your notes go in a hidden part of your Google Drive that only Neatly can use. They're encrypted with your sync password first, so Google can't read them, and Neatly can't see anything else in your Drive. If you build Neatly yourself, this needs [some setup](windows/README.md#signing-in-with-google-in-your-own-build) first. A folder doesn't.

To delete your notes from Drive, turn off sync on all of your devices, then open [Google Drive](https://drive.google.com) on a computer and go to **Settings** > **Manage apps** > **Neatly** > **Options** > **Delete hidden app data**.

**With a folder**

A file syncing app such as [Syncthing](https://syncthing.net) can copy a folder of encrypted files straight between your devices, with no account.

1. Install a file syncing app on each device, then make a new, empty folder and share it between them.
2. On one device, open **Sync** in Neatly, choose **Use a folder instead** and that folder, and make a sync password.
3. When that device's files have arrived on the next one, open **Sync** there, choose the same folder and type the same password.

**Either way**

- Notes, checklists, photos, labels and reminders sync. **Locked notes don't:** they stay on the device where you locked them, and locking a note removes it from your other devices.
- Edits to different parts of a note are combined. If you change the same text on two devices before they sync, the later one shows and the other is kept in Version history.
- Keep your sync password somewhere safe. Nobody can recover it for you.
- Sync isn't a backup. Something you delete on one device is deleted on all of them.

## Backing up your notes

Both options are in Settings, and a backup from one app opens in the other:

- **Automatic backups** save a password-protected copy every day or week to a folder you choose, and keep the newest seven. If you forget the password, they can't be opened.
- **Back up notes** saves a copy whenever you like. This file isn't encrypted, so keep it somewhere safe.

Locked notes and photos aren't included in either kind.

## Keyboard shortcuts

| Action | Windows | Android |
| --- | --- | --- |
| New note | Ctrl + N | Ctrl + N |
| New checklist | Ctrl + Shift + N | Ctrl + Shift + N |
| Quick note over any app | Ctrl + Alt + N | |
| Search, or find in the open note | Ctrl + F | Ctrl + F |
| Bold, italic, underline | Ctrl + B / I / U | Ctrl + B / I / U |
| Link to another note | Ctrl + K | Ctrl + K |
| Undo, redo | Ctrl + Z / Y | Ctrl + Z / Y |
| Make a checklist item a sub-item, or not | Tab, Shift + Tab | Tab, Shift + Tab |
| Back, forward | Alt + Left / Right | |
| Hide or show the note beside the list | F9 | |
| Pin or unpin the open note | | Ctrl + P |
| Settings | | Ctrl + , |
| Help | F1 | |

## Installing

There's no ready-made download yet, so for now you build Neatly from this repository. Start by getting a copy:

```
git clone https://github.com/Cubepad/neatly.git
```

**Android 13 or later**

1. Install [Android Studio](https://developer.android.com/studio) and open the `neatly` folder in it.
2. Connect your phone with USB debugging turned on, then press **Run**.

Or, from the command line in that folder: `./gradlew :app:installDebug`

**Windows 11**

1. Install the [.NET 10 SDK](https://dotnet.microsoft.com/download).
2. In the `neatly` folder, run:

```
powershell -ExecutionPolicy Bypass -File windows/install.ps1
```

That puts Neatly in your Start menu. Run it again to update. If Windows offers to install the Windows App Runtime the first time you open Neatly, accept it.

The Help page in each app explains every feature.

## The code

| Folder | What's in it |
| --- | --- |
| [`app`](app) | The Android app: Kotlin, Jetpack Compose, Material 3 Expressive, Room, SQLCipher, Glance, WorkManager and Coil |
| [`windows`](windows) | The Windows app: C#, .NET 10, WinUI 3 and SQLite. [Its README](windows/README.md) explains how it's put together |
| [`spec`](spec) | [How syncing works](spec/sync.md): the file format, the encryption and how changes are combined |
| [`fixtures`](fixtures) | Notes, backups and sync folders that both apps' tests read, so they keep agreeing with each other |

To run the tests:

```
./gradlew :app:testDebugUnitTest
dotnet test windows/Neatly.Core.Tests
```

`./gradlew :app:connectedDebugAndroidTest` runs the ones that need a phone or emulator. Use an emulator, not a phone with your own notes on it. The Windows README covers [checking the Windows app's window](windows/README.md#testing).

The notes in the pictures are made up.
