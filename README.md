# Neatly

A private notes app for Android. Your notes, checklists, photos and reminders live in one place, encrypted on your phone, with no account to create.

![Three phones showing Neatly: a note with a photo, the home screen, and a packing checklist](docs/images/neatly-hero.png)

## What you can do

**Write it down**
- Format your notes with headings, bold, italic, lists, quotes and highlights.
- Make checklists with sub-items, due dates and a progress bar.
- Add photos, sketches and dictation to any note.
- Link notes together by typing `[[`, and see which notes link back.
- Paste a web address to get a preview card.
- Share a note as a picture.

**Stay on top of things**
- Set reminders in plain words: "tomorrow 6pm", "in 20 min", "every monday 8am".
- Write "Call Sam tomorrow at 6" and Neatly offers the reminder for you.
- See upcoming reminders and open tasks at the top of the home screen.
- Put a note, a checklist, today's plan or a quick-note button on your home screen with widgets.

**Find it again**
- Organise with labels, colours and pins. Give each label its own colour and icon.
- Search everything, including the archive and trash, and filter by type, label, colour, reminders or links.

![Three phones showing Neatly: typing a reminder as "friday 10am", the notes grid, and the colour themes](docs/images/neatly-features.png)

**Make it yours**
- Choose light, dark or pure black, and pick from the built-in colour themes.
- Use the colours from your wallpaper, or create your own theme.
- On a tablet, keep your list and note side by side, or open a note full screen to write.

![Three phones showing Neatly in the dark theme: search results, the home screen, and the notes grid](docs/images/neatly-dark.png)

## Your privacy

- **No account, ads or tracking.** Your notes stay on your phone unless you share them, sync them or back them up.
- **Encrypted.** Your notes and photos are encrypted on your device.
- **Locked notes.** Put sensitive notes behind your fingerprint, face or screen lock, or lock the whole app. If you remove your phone's screen lock, locked notes can't be recovered. On Windows they open with Windows Hello, and a recovery code opens them if your PIN is reset.
- **Rarely online.** Neatly only goes online to fetch link previews, which contacts the linked website and can be turned off in Settings, and to sync if you've signed in with Google. Dictation uses your phone's own speech service.

## Syncing with your PC

Neatly has a [Windows app](windows/README.md), and the two can keep the same notes. It's free, and there's no Neatly server. Pick one of these and use it on all of your devices.

**With your Google account**

1. On one device, open **Sync** in Neatly (on Android it's in Settings), choose **Sign in with Google** and make a sync password.
2. Do the same on your other devices, with the same Google account and sync password.

Your notes go in a hidden part of your Google Drive that only Neatly can use. They're encrypted with your sync password first, so Google can't read them, and Neatly can't see anything else in your Drive. To delete them from there, turn off sync on all of your devices, then open [Google Drive](https://drive.google.com) on a computer and go to **Settings** > **Manage apps** > **Neatly** > **Options** > **Delete hidden app data**.

**With a folder**

A file syncing app such as [Syncthing](https://syncthing.net) can copy a folder of encrypted files straight between your devices, with no account.

1. Install a file syncing app on each device, then make a new, empty folder and share it between them.
2. On one device, open **Sync** in Neatly, choose **Use a folder instead** and that folder, and make a sync password.
3. When that device's files have arrived on the next one, open **Sync** there, choose the same folder and type the same password.

**Either way**

Notes, checklists, photos, labels and reminders sync. **Locked notes don't:** they stay on the device where you locked them, and locking a note removes it from your other devices. If you change the same text on two devices before they sync, the later one shows and the other is kept in Version history.

Sync isn't a backup. Something you delete on one device is deleted on all of them.

## Backing up your notes

Unless you sync, your notes are only on your phone, so it's worth keeping a backup. Both options are in Settings:

- **Automatic backups** save a password-protected copy every day or week to a folder you choose. If you forget the password, those backups can't be opened.
- **Back up notes** saves a copy whenever you like. This file isn't encrypted, so keep it somewhere safe.

Locked notes and photos aren't included in either kind of backup.

## Keyboard shortcuts

If you use a keyboard with your phone or tablet:

| Shortcut | Action |
| --- | --- |
| Ctrl + N | New note |
| Ctrl + L | New checklist |
| Ctrl + F | Search, or find in the open note |
| Ctrl + B / I / U | Bold, italic, underline |
| Ctrl + K | Link to another note |
| Ctrl + P | Pin or unpin |
| Ctrl + Z / Y | Undo, redo |
| Ctrl + , | Settings |

## Installing

Neatly needs Android 13 or later. There's no ready-made download yet, so for now you install it from the source code:

1. Install [Android Studio](https://developer.android.com/studio).
2. Choose **Clone Repository** and enter `https://github.com/Cubepad/neatly.git`.
3. Connect your phone with USB debugging turned on, then press **Run**.

Prefer the command line? With your phone connected, run this in the project folder:

```
./gradlew :app:installDebug
```

Once it's on your phone, the Help page in the app explains every feature.

## Built with

Kotlin, Jetpack Compose, Material 3 Expressive, Room, SQLCipher, Glance, WorkManager and Coil.

The notes in the screenshots are sample data.
