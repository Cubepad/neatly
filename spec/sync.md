# How Neatly syncs

The Android and Windows apps both follow these rules. If the code and this file disagree, one of them is a bug.

Status: built in both apps. Notes, checklists, labels, reminders and photos sync. Locked notes don't, on purpose. See "Built so far" at the end.

## The idea

Devices share a folder. It's either an ordinary folder, which something else such as Syncthing copies between them, or the hidden folder that Google Drive gives each app (see "Google Drive"). Everything else here is the same for both. All of a person's devices must use the same one.

- Each device writes only inside its own subfolder, so two devices never write the same file.
- Each device's subfolder holds its copy of every note, so losing any one subfolder loses no notes. Photos are stored once, and any device that has one can put it back.
- Notes merge part by part. Changes to different parts of a note never compete.
- Everything about your notes is encrypted before it reaches the folder.
- **A missing or unreadable file never means "delete".** Only a deletion record does.

## The folder

```
<sync folder>/
  <deviceId>/
    key.json              the sync key, locked with the password
    device.nsync          this device's name and settings
    notes/<syncId>.nsync
    labels/<syncId>.nsync
    deleted/<syncId>.nsync
    photos/<name>.nsync
```

All ids are lowercase UUIDs. A photo's `<name>` is a lowercase UUID, optionally starting `sk-` (sketch) or `cam-` (camera). On Android it's the stored file's name without `.img`. Ignore any file or folder that doesn't match these names exactly. That covers Syncthing's own files, its `sync-conflict` copies and our `.tmp` files.

A device makes its `deviceId` at random when sync is turned on and keeps it in private storage. Reinstalling makes a new device.

## The key

One random 256-bit sync key encrypts everything. It's made once, by the first device. `key.json` holds it, locked with the sync password:

```json
{"app": "neatly-sync", "format": 1, "keyId": "<uuid>", "kdf": "PBKDF2-SHA256", "rounds": 600000,
 "salt": "<base64, 16 bytes>", "iv": "<base64, 12 bytes>", "key": "<base64, 32 bytes + 16-byte tag>"}
```

- Normalise the password to Unicode NFC, then encode it as UTF-8. Without this, "å" typed on two devices may not match.
- Require at least 10 characters. Accept `rounds` from 100,000 to 2,000,000 and refuse anything else.
- The key is sealed with AES-256-GCM. The authenticated data is the UTF-8 text `neatly-sync-key|1|<keyId>|<rounds>`.
- On the device, store the unlocked sync key in Android Keystore or DPAPI protection. Never store the password.

**Setting up.** The person chooses *Start syncing* (makes a key) or *Join* (needs another device's `key.json`). If Join finds none, say the folder hasn't finished copying and wait. Never make a key in its place. If Start finds one, offer Join instead.

**Two different `keyId`s** mean sync was started twice. Stop syncing and ask which to keep. The other device then joins, and rewrites its files with the kept key.

**Changing the password** rewrites only this device's `key.json`. The old password works until it's changed on every device, and the app must say so. It doesn't lock out someone who already has the key; that needs a new sync folder.

## Google Drive

Every Google account has a hidden folder for each app, `appDataFolder`. Neatly asks only for the `drive.appdata` scope, which can't see anything else in Drive. The folder belongs to the Google Cloud project, not to one client ID, so the Android and Windows clients share it **only while they're in the same project**. (Google doesn't document this. It was tried on 31 December 2026.)

- There are no subfolders. A file's Drive name is its whole path, such as `<deviceId>/notes/<syncId>.nsync`, and its MIME type is `application/octet-stream`. If two files have the same name, use the one changed last, and delete both when deleting that path.
- **Encryption doesn't change.** The sync password is still needed, so Google can't read the notes. Neatly never sends Google the password or the key.
- **Listing:** the first time, get `changes/startPageToken` and then list every file. After that ask only for changes since that token, which is one small request when nothing's new. List everything again if the token is refused, and every 6 hours.
- **New files** get an id from `files/generateIds` first, so trying again after a lost reply can't make a second copy. A 409 means the first try worked.
- Files over 5 MB need a resumable upload.
- **Trying again:** wait and retry for 429, 5xx, and 403 with `rateLimitExceeded` or `userRateLimitExceeded`. For 401, get a new access token once. If Drive still can't be reached, stop the whole sync: don't treat files as missing or damaged.
- Look for changes every 30 seconds while the app is open. Drive can't tell an app without a server that something's new.
- **Two more reasons to stop and ask:** the person has to sign in again, or their Google storage is full.
- **Signing in** uses a browser on Windows (loopback address and PKCE) and Google's account picker on Android. When signing in again, refuse a different account. Its hidden folder is a different one.
- **Turning sync off** forgets the sign-in on that device only. Don't revoke it: that can sign out the person's other devices too.

A Google Cloud project in "Testing" signs people out after 7 days. It has to be "In production" for real use.

## Encrypted files (`.nsync`)

| Bytes | |
| --- | --- |
| 8 | `NEATLYSN` in ASCII |
| 1 | format, `1` |
| 16 | `keyId`, in the order its text shows (.NET's `Guid.ToByteArray()` reorders bytes by default) |
| 12 | random IV, new for every write |
| rest | AES-256-GCM ciphertext, then its 16-byte tag |

The authenticated data is the first 25 bytes followed by the file's path in UTF-8 with `/` separators and no extension, for example `<deviceId>/notes/<syncId>`. A file that's been moved or renamed then fails to open.

Photos hold image data (see Photos). Everything else is UTF-8 JSON. Skip JSON files over 8 MB and photos over 32 MB, and tell the person. Replace unpaired surrogates in text with U+FFFD before writing.

**What the folder still reveals,** to Google too if it's in Drive: how many notes, labels, photos, deletions and devices there are, file sizes and when files change. Syncthing's own file versioning, if turned on, keeps old copies of files, including deleted ones.

## What's in a file

**A stamp** says when something changed and on which device: `[time, device]`, with the time in milliseconds. To keep files small, each file lists its devices once and refers to them by position.

**A `seen`** says how much something includes: for each device, the time of its latest change in there, as `{"device": time}`. It *covers* a stamp if it has an entry for that device at least as high. No entry means not covered.

A **note**:

```json
{"format": 1, "syncId": "…", "devices": ["<deviceId>", "<other deviceId>"],
 "createdAt": 1795996800000, "updatedAt": 1796083200000,
 "color": "default", "pinned": true, "pinOrder": 0, "archived": false, "locked": false,
 "trash": null, "reminder": {"at": null, "repeat": "none"}, "showLinkPreviews": true,
 "labels": {"<label syncId>": true},
 "photos": {"<name>": 1048576},
 "stamps": {"": [1795996800000, 0], "pinned": [1796080000000, 1], "labels/<label syncId>": [1796081000000, 0]},
 "deleted": {},
 "contents": [{
   "seen": {"0": 1796083200000, "1": 1796080000000},
   "title": "Shopping", "body": {"isChecklist": true, "text": ""},
   "items": [{"id": "…", "text": "Milk", "checked": true, "indent": 0, "due": null, "pos": 1048576,
              "stamps": {"": [1795996800000, 0], "checked": [1796080000000, 1]}}],
   "removed": {"<item id>": {"0": 1796083200000}},
   "stamps": {"": [1795996800000, 0], "title": [1796083200000, 0]}}]}
```

| Has its own stamp | Notes |
| --- | --- |
| `color`, `archived`, `showLinkPreviews` | |
| `locked` | Always `false`. See Locked notes |
| `pinned` with `pinOrder` | One part, `pinned` |
| `reminder` | Time and repeat together |
| `trash` | `null`, or `{"at": time, "seen": …}` with the contents' `seen` when it was put in the trash |
| each label | `false` once taken off |
| each photo | Its position, or `null` once taken off |
| `title` | |
| `body` | The text, and whether the note is a checklist |
| each item's `text`, `checked`, `indent`, `due`, `pos` | |

In `stamps`, `""` is the stamp for every part not listed. `updatedAt` is the higher of the two when merging.

A **label** has `format`, `syncId`, `devices`, `name`, `color`, `icon`, `createdAt`, `stamps` and `deleted`. `name`, `color` and `icon` each have their own stamp. `color` is one of the note colours, and the icons are the names in Android's `LabelLook.kt`. Either is left out if nobody ever chose one, and `"default"` if someone chose to have none. An app that doesn't know a colour or icon shows the label without it, and keeps it. A **deletion** has `format`, `syncId`, `devices`, `kind` (`note` or `label`), `deletedAt` and `deleted`. **`device.nsync`** has `format`, `name`, `app`, `appVersion`, `trashDays`, `wroteAt` (when it was last written) and `writes`, a number that goes up each time.

Write `device.nsync` whenever a sync writes anything else, and at least once a day. Writing it on every sync would set off the other devices, and theirs would set off this one, forever.

**Order.** Items and photos sort by `pos`, then by id. Leave gaps of 2^20, give something moved a `pos` between its new neighbours, and renumber the list if there's no room. Moving one item changes only its own `pos`, plus its sub-items'.

**Files are untrusted, even once they open.** Photo names become file names, so refuse any that don't match exactly. Never shorten text to fit a limit, because the shortened note would then sync back. Skip the note and tell the person instead.

**Keep what you don't understand.** Write unknown fields and their stamps back unchanged, including those inside items. Do the same for labels and photos you haven't received yet. If `format` is higher than the app supports, leave the note alone and ask the person to update.

## Making a change

1. The new time is the later of now and 1 more than every time anywhere in the note, including its `deleted`.
2. Stamp only the parts that changed, with that time and this device.
3. If the contents changed, also set this device's entry in the contents' `seen` to that time.

Compare the note with the last synced version to find what changed, so no screen has to keep track. Do it within a few seconds of a change, even if the folder can't be reached: everything found together gets the same time. Step 1 means a later change always wins over the one it was based on, even if a clock is wrong.

- **Removing an item** keeps it in the file, hidden, and sets `removed[id]` to the contents' new `seen`.
- **Changing an item that has a `removed` entry** also stamps its `text`. Otherwise ticking an item that had come back would hide it again.
- **Switching between text and checklist** stamps `body`, and removes every item before adding new ones. If someone else was changing the list, a text note can end up with items. Keep them in the file, but never show them.
- **Deleting for good** sets the note's `deleted` to cover every stamp and `seen` in it. The note disappears from the app at once, but its file stays until every device has the deletion (see Clearing).
- **Undoing that** stamps every part again and keeps `deleted`. The contents' `seen` covers everything `deleted` does, plus this change.

## Merging

Merge every other device's version of a note into this device's, one at a time and in any order. Merging isn't a change, so it never makes new stamps.

**Each part:** the higher stamp wins: first the time, then the device id compared as text. Equal stamps should mean equal values. If they don't, the value that's higher as text wins, so every device still picks the same one.

**`seen`, `deleted` and each `removed` entry:** for each device, keep the higher time.

**Items** in both versions merge part by part. If only one version has an item, keep it, unless the other's `seen` covers all its stamps. That means it was removed there and cleared.

**A removed item shows again** if its `removed` entry doesn't cover its `text` stamp, or it's unticked and the entry doesn't cover its `checked` stamp. So rewording an item, or unticking it, beats someone else clearing it at the same time.

**A note is deleted** if `deleted` covers every stamp and `seen` in it. Hide it everywhere, and remove its Version history and reminder. Otherwise it shows, so a change the deletion didn't know about brings the note back.

**A note is in the trash** if `trash` is set and its `seen` covers the contents' `seen`. So editing a note on one device takes it out of the trash if another put it there at the same time.

### When text can't be merged

If two devices change the same title, the same item's text, or the same note's text while apart, only one can show. After merging two versions, check each: if it showed text that the result doesn't, and the other version's `seen` doesn't cover that text's stamp, save it whole in Version history and tell the person. The message reads like: "Also edited on Laptop. The other text is in Version history."

This also catches less obvious cases, such as one device turning a list into text while another adds to it. Don't save a version that's already there. Version history keeps 25 versions of a note: when trimming, remove ordinary versions before these.

**Ordinary updates** also save the replaced text to Version history, at most once every 10 minutes per note, so someone typing elsewhere doesn't push out older versions. Text written on this device since the last saved version is always saved. Otherwise the device where it was typed could be the one without a copy.

### Clearing

What's been removed stays in the encrypted files, hidden, until every device knows. Throwing it away sooner looks harmless but isn't: the simulation found devices ending up with different notes.

- **A removed item:** delete it and its `removed` entry once every device's file for the note covers both the entry and all the item's stamps.
- **A deleted note or label:** once every device's file shows it as deleted, with a `deleted` that covers everything in this device's copy, replace the file with a record in `deleted/`. Keep those records for good.

Don't clear anything if a device's file is missing or won't open. A record in `deleted/` counts as a file that shows the note as deleted.

A device that's gone for good stops anything being cleared, so suggest removing one that hasn't synced for 60 days.

`simulate.py` runs these rules over random changes, stale files and wrong clocks. Run it after any change to this section.

## Photos

Photos are the easy part: each has its own random name and its picture never changes, so two devices can't disagree about one.

- Before saving a photo, both apps shrink it to 2,048 pixels on its longest side and save it again as JPEG (quality 88), or PNG for sketches and pictures with transparency. This also removes the location and camera details.
- The device that adds a photo writes it to `photos/`. The others copy it into their own storage, not into their own subfolder, so the folder holds each photo once.
- **If no subfolder has a photo that a note lists,** any device that has it writes it. This is what repairs a lost subfolder.
- Copy photos last, after notes have been merged and written, so a slow photo never holds up text. Show "This photo hasn't arrived yet" until it does.
- Only accept JPEG or PNG, checked by the first bytes, and no more than 4,096 pixels on a side. Check the size before decoding.
- Delete this device's copy in the folder 30 days after the last note stopped listing the photo. A device that hasn't synced yet could still bring it back. If no note's file mentions the photo at all, delete the copy straight away: its note was deleted, and every device knows.
- Before deleting a photo from the app's own storage, check every note, because notes made by older versions can share one.
- Duplicating or combining notes copies the photos under new names, so new notes never share one.

## Locked notes

Locked notes don't sync. They stay on the device where they were locked, and nothing about them is written to the folder.

- **Locking a note that has synced deletes it for good, as far as the other devices are concerned.** It leaves them the next time they sync, with its Version history and photos. Say so before locking.
- **While it's locked, ignore anything that arrives for it.** If someone changed the note elsewhere before hearing about the lock, that device keeps its copy, as with any deletion.
- **Unlocking undoes the deletion.** Every part is stamped again and the note comes back everywhere. If another device kept a copy, the two merge, and text that can't be merged goes to Version history.
- **Don't lock a note while one of its photos is still on its way.** It would be deleted elsewhere before it got here.
- Turning sync on skips locked notes. If a backup restored on another device has the same note unlocked, it's a separate copy there until the lock is removed here.

`locked` and the list in `contents` are left from a design where locked notes synced. Always write `false` and one entry. Treat anything else, or an entry with `sealed`, like a higher `format`.

## Special cases

**Notes open in the editor.** Save what's been typed first, then merge and show the result. If there's still something unsaved, hold the incoming version until the next sync.

**Blank notes** aren't written until they have something in them. A note with only photos isn't blank, even on a device that can't show them.

**Very big notes.** Android can't read a stored row over 2 MB, and one that big would stop its list from loading. It skips notes whose file is over 1.5 MB and tells the person.

**Labels with the same name** (trimmed, ignoring case): keep the one with the lower `syncId`, move the other's notes to it, then delete the other. Merge labels before notes.

**The same note under two ids.** Backups made before notes had ids give each note a new one wherever they're restored. If two notes were created in the same millisecond and have the same text, items, ticks and photos, and both or neither are in the trash, keep the one with the lower `syncId`, move the other's Version history to it, and delete the other.

**Emptying the trash automatically** uses the longest `trashDays` of all devices in the folder. If any device's can't be read, wait.

**Reminders** sync, so every device shows them. Marking one done or snoozing it is a change, and applies everywhere. Snoozing one that repeats isn't: it comes back later on that device only, so the times it repeats at stay the same.

**A repeating reminder moving on after it fires isn't a change.** Each device works out the next time from its `at` and `repeat`, and leaves the synced version alone. If the note's time is one that repeating from the synced `at` reaches, it moved on by itself. Otherwise a daily reminder going off could undo someone changing its time on another device.

**Settings, templates and Version history** stay on each device.

## Reading and writing safely

- Write to `<name>.tmp`, then rename it. If a system can't rename over a file, write in place: a half-written file won't open, and readers try again later.
- Only mark an item as written once the write has finished. After a crash, write it again.
- Write this device's files after merging, and only those that changed.
- Write a cleared note's record in `deleted/` before removing its file from `notes/`. If the note comes back, do the reverse.
- To find changes, compare each file's size and modified time with last time. Read everything again once a week, and whenever the person asks.
- If a file won't open, keep the version you have and try again. After a day, tell the person.
- If the sync folder, or this device's subfolder, is missing or empty when it shouldn't be, stop and ask. Don't delete anything and don't start again.
- If `writes` in this device's own `device.nsync` is higher than this device remembers, a copy of the app is using the same id. Take a new `deviceId`.

**When to sync:** when the app opens, 5 seconds after the last change, and in the background. Android allows that about every 15 minutes. Windows can watch the folder, and also syncs every 5 minutes and as it closes. While Android's app is on screen, it looks every 20 seconds.

**Removing a device** is the one time a device touches another's subfolder. The person asks for it, and this device merges everything there first, copies any photos only that subfolder has into its own, then deletes it.

## Known limits

- If two devices change the same title, the same item or the same block of text while apart, one shows and the other is in Version history. Text isn't merged word by word.
- If text is still only in Version history when the note is deleted for good, it goes too.
- Something deleted for good stays in the encrypted files until every device has synced the deletion.
- If two devices add lists at the same spot while apart, the items can end up mixed together, and a sub-item can end up under a different item.
- A clock set far ahead wins until the others catch up. No text is lost, because the other text is saved.
- Locking a note removes it from the other devices only when they next sync. It can't take back copies in a backup or in Syncthing's file versioning.
- A locked note is only on one device, so losing that device loses the note.
- Someone who can write to the folder can't read or forge notes, but can delete files or put old ones back. Neither changes notes a device already has.

## What each app must store

| Where | What |
| --- | --- |
| Notes, labels | `syncId`, all stamps, `seen`, `removed`, `deleted`, unknown fields, and labels and photos not received yet |
| Deleted notes and labels | Everything above until they're cleared, then `syncId`, `kind`, `deletedAt`, `deleted` |
| Version history | Whether it was saved because it couldn't be merged, and which device wrote it |
| Photos | When each of this device's copies in the folder was last listed by a note |
| Sync state | `deviceId`, the protected sync key, `writes`, the last version written of each item, and each file's last size and time |

Before sync is first turned on there's no `deviceId`. At that point, stamp every part of every note, label and deletion with its `changedAt` and this device.

## Built so far

Everything here is built in both apps: `windows/Neatly.Core/Sync/` and `app/.../sync/` are the engine. `DriveFolder.cs` and `DriveFolder.kt` are the Google Drive folder. `SyncRunner.cs` and `FolderSync.kt` decide when it runs, and `SyncPage.xaml` and `SyncScreen.kt` turn it on.

- `fixtures/sync-merges.json` holds merges and edits that both apps must answer identically. `fixtures/sync-windows/` and `fixtures/sync-android/` are folders each app wrote and both must open.
- Both apps' tests also run the random histories from `simulate.py` on the real code, and whole simulated devices with late files, failed writes and restarts.
- `LockedNoteTests.cs` covers locking on Windows, and `SyncerTests.cs` covers what it does to sync.
- `DriveTests.cs` and `DriveTest.kt` sync through a pretend Google Drive, including one that drops connections, loses answers and refuses requests.
- `Neatly.exe --check sync report.txt` and `--check google` run the Windows app's window against a second pretend device.

Not done:

- "After a day, tell the person" about a file that won't open appears on the Sync screen only.
- Google sync has been tried between a real phone and a Windows PC. Folder sync has only been tried with an Android emulator, copying the folder by hand, and not with Syncthing itself.
