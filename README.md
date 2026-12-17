# Neatly

A private, offline-first notes app for Android, built with Jetpack Compose and Material 3 Expressive.

![Three phones showing Neatly: a note with a photo, the home screen, and a packing checklist](docs/images/neatly-hero.png)

Notes, checklists, photos and reminders in one place. No account, and your notes are encrypted on your phone.

## Features

**Write**
- Rich text: headings, bold, italic, lists, quotes and highlights
- Checklists with sub-items, due dates and a progress bar
- Photos, sketches and dictation in any note
- `[[Links]]` between notes, with backlinks
- Preview cards for web addresses, with or without `https://`
- Share a note as an image card

**Stay on top of things**
- Reminders in plain words: "tomorrow 6pm", "in 20 min", "every monday 8am"
- Reminder suggestions picked up from what you wrote
- Upcoming reminders and open tasks at the top of the home screen
- Widgets for a single note or checklist, your notes, today's plan and quick capture

**Find it again**
- Labels, note colours and pinning
- Search across notes, the archive and the trash, with filters for type, label, colour, reminders and links

![Three phones showing Neatly: typing a reminder as "friday 10am", the notes grid, and the colour themes](docs/images/neatly-features.png)

**Make it yours**
- Light, dark and pure black, with built-in colour themes
- Colours from your wallpaper, or a theme you create yourself
- A two-pane layout on tablets, with a full-screen view for writing

![Three phones showing Neatly in the dark theme: search results, the home screen, and the notes grid](docs/images/neatly-dark.png)

## Privacy

- No account, no ads, no analytics.
- Notes are stored in an encrypted database (SQLCipher), and photos are encrypted too.
- Sensitive notes can be locked in a vault behind your fingerprint, face or screen lock. The whole app can be locked the same way.
- Backups are encrypted with a password you choose.
- Neatly itself only goes online to fetch link previews, which you can turn off in Settings. Dictation uses your phone's own speech service.

## Keyboard shortcuts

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

## Building

You need Android Studio with Android SDK 37, and JDK 17 or newer. Neatly runs on Android 13 (API 33) and later.

```
git clone https://github.com/Cubepad/neatly-android.git
cd neatly-android
./gradlew :app:assembleDebug
```

Run the unit tests with:

```
./gradlew :app:testDebugUnitTest
```

Release builds are minified with R8 and signed with the debug key so they can be installed for testing. Set up your own signing key before publishing.

## Built with

Kotlin, Jetpack Compose, Material 3 Expressive, Room, SQLCipher, Glance, WorkManager and Coil.

The notes in the screenshots are sample data.
