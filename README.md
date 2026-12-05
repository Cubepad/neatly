# Neatly

A private, offline-first notes app for Android, built with Jetpack Compose and Material 3 Expressive.

## Features

- **Notes and checklists** with rich text (bold, italic, headings, lists, highlights), nested checklist items and due dates.
- **Photos, dictation and sketches** in any note, plus share-as-image cards.
- **Reminders** that repeat, with quick picks or plain-words input ("tomorrow 6pm", "in 20 min", "every monday 8am").
- **Labels, colours, pinning and fast search** with filters for type, label, colour, reminders and links.
- **Links**: preview cards for web addresses (with or without `https://`) and `[[links]]` between notes with backlinks.
- **Privacy**: an encrypted database (SQLCipher), locked notes in a vault, app lock with biometrics, and encrypted backups.
- **Home screen widgets**: a single note or checklist you can tick, pinned/recent notes, today's reminders and to-dos, and quick capture.
- **Tablets and keyboards**: list-detail layout, full-screen note view and keyboard shortcuts.
- **Themes**: several colour themes, wallpaper colours, your own custom themes and pure black.

## Building

Requirements: Android Studio with Android SDK 37, JDK 17 or newer. Minimum Android version: 13 (API 33).

```
./gradlew :app:assembleDebug
```

Release builds are minified with R8. The release build type is signed with the debug key so it can be installed for testing; set up your own signing config before publishing.

Unit tests:

```
./gradlew :app:testDebugUnitTest
```

## Privacy

Neatly has no account and no analytics. Everything is stored encrypted on the device. It only goes online to fetch link previews, which can be turned off in Settings.
