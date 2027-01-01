# Neatly privacy policy

Last updated: 31 December 2026

This covers the Neatly notes app for Android and Windows, made by David Olaniyan.

**In short:** your notes stay on your devices unless you choose to sync, share or back them up. There's no Neatly server, so the developer never receives your notes or anything else about you. Neatly has no ads, analytics or tracking.

## What's kept on your device

Neatly keeps your notes, checklists, photos, labels, reminders and settings on your device. Notes and photos are encrypted there.

## Syncing with Google Drive

This is optional and off until you sign in with Google.

- **What Neatly can access:** only its own hidden folder in your Google Drive. It asks for one Google Drive permission, `drive.appdata`, which doesn't let it see your other files.
- **What it stores there:** your notes, checklists, photos, labels and reminders, so your other devices can get them. Locked notes are never uploaded.
- **Encryption:** everything about your notes is encrypted on your device before it's uploaded, with a key protected by the sync password you choose. Neatly doesn't send that password to Google or to the developer. Google can still see how many files there are, their sizes and when they change.
- **What it keeps about your account:** your email address, to show which account you're using, and on Windows the sign-in Google gives it, which is encrypted. Both stay on your device. Neatly never sees your Google password.

Neatly uses what it gets from Google only to sync your notes. It isn't sold, used for ads, used to train AI, or passed to anyone else, and nobody reads it. Neatly's use of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements.

Google handles your account and the files in your Drive under [its own privacy policy](https://policies.google.com/privacy).

## Syncing with a folder

You can sync through a folder instead, using an app such as Syncthing. Neatly encrypts the files in the same way. The app you choose copies them, under its own privacy policy.

## Other times information leaves your device

- **Link previews (Android):** when a note has a web link, Neatly contacts that website to get its title and picture. Like any site you visit, it can see your IP address. You can turn this off in Settings.
- **Dictation (Android):** this uses your phone's speech service, which has its own privacy policy.
- **Sharing and backups:** these go wherever you send or save them. Automatic backups are encrypted with a password. Backups you make yourself with **Back up notes** aren't encrypted.

## Deleting your information

- **On Android:** delete your notes in Neatly, or uninstall it to remove everything it kept on the device.
- **On Windows:** delete your notes in Neatly, or close it and delete the folder `%LOCALAPPDATA%\Neatly` to remove everything.
- **From Google Drive:** turn off sync in Neatly on all of your devices. Then open [Google Drive](https://drive.google.com) on a computer and go to **Settings** > **Manage apps** > **Neatly** > **Options** > **Delete hidden app data**.
- **Neatly's access to your Google account:** remove it at any time in [your Google account's connections](https://myaccount.google.com/connections).

Backups, and copies in a sync folder, stay until you delete them.

## Changes

If this policy changes, the new version will be on this page with a new date. Earlier versions are in the page's history on GitHub.

## Questions

[Open an issue on GitHub](https://github.com/Cubepad/neatly/issues). Issues are public, so please leave out anything private.
