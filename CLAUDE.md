# Notes+ — Claude working notes

Android app (Java, no Kotlin, no Compose, no DI framework). A plain notes app on the
surface; a hidden encrypted media vault underneath, reachable only via a secret gesture.

## Build & run

```bash
./gradlew assembleDebug          # Windows: gradlew.bat assembleDebug
./gradlew installDebug
./gradlew lint
```

- Gradle Kotlin DSL + version catalog. **Add every dependency to `gradle/libs.versions.toml`
  first**, then reference it as `libs.x.y` in `app/build.gradle.kts`. Never hardcode a
  coordinate string in the build file.
- `namespace` / `applicationId` = `org.flexstudios.notes.plus`; minSdk 24, target/compile 36.
- Java 11 source/target. Annotation processors: Room, Glide. No kapt/ksp.
- Release build has `isMinifyEnabled = false` (Drive's JSON is read by reflection) and signs with `D:/User/Data/Notes-Plus-Keystore`, whose password
  is `NOTES_PLUS_KEY_PASSWORD` in `~/.gradle/gradle.properties`, never here. `app/src/main/baseline-prof.txt` is the startup profile.

## Architecture

No MVVM, no repository layer. Activities talk to Room DAOs directly and hop threads with
`AppDatabase.IO` (the one shared 4-thread pool) + `runOnUiThread`. Never create a new
executor per click. Media operations go through `VaultMedia`, never re-implemented in a
screen.

**Persistence** — `AppDatabase` (Room, singleton, version 25, `notes_database`)

| Entity | Table | Notes |
|---|---|---|
| `NoteEntity` | `notes` | The cover notes app. `type` picks the editor, `content` is searchable text, `data` is the type's JSON (see `NoteData`), media in `filesDir/notes/<id>/` (plain, not vault-encrypted). `uuid`/`account`/`rev`/`dirty`/`deleted`/`media` belong to `NoteSync` |
| `VaultEntity` | `vaults` | id 1 = "Main Vault". `lockValue` is plaintext; `uuid` is the cross-device identity |
| `SecretEntity` | `secrets` | One row per hidden media file; `fileName` is the key everywhere |
| `AlbumEntity` | `albums` | Scoped to a vault; has a `uuid` |
| `ChatStore.Vault` / `.Conversation` / `.Message` | `chat_vaults` / `chat_threads` / `chat_messages` | The chat space. Separate tables on purpose: no gallery query can ever return a chat vault |

Migrations 2→13 are hand-written in `AppDatabase`; 9→10 adds the `secrets` indexes (which
must match the `@Index`es on `SecretEntity` exactly), 10→11 adds `durationMs`, 11→12 adds note
`type`/`data`/`color`/`pinned`, 12→13 the note sync columns (backfilling `uuid`), 13→14 the
chat tables, 14→15 chat vault sync (`updatedAt`/`dirty`/`deleted`) and conversation `moved`,
15→16 chat media, nicknames and shared backgrounds, 16→17 chat photos, ID aliases and list
backgrounds, 17→18 group notes, group chats and message senders, 18→19 sent notes (`sentTo`,
`sentMedia`, `sharedFrom`), 19→20 `archived` and `folder` (how a note is filed), 20→21 `template`, 21→22 `hidden`, 22→23 vault `lockChangedAt`, 23→24 `trashed`, 24→25 `secrets.dateEditedAt`. Only `fallbackToDestructiveMigrationFrom(1)`
is on, so a missing migration now crashes instead of wiping the vault — **always add it**.
`onOpen` seeds vault 1 asynchronously; setup calls `AppDatabase.ensureMainVault` itself so it
never races the unlock screen.

**Media storage** — `filesDir/vault/<fileName>`, Tink streaming AEAD (AES256_GCM_HKDF_4KB)
under an Android Keystore master key, via `VaultCrypto.openRead/openSeekable/write`. This is
byte-compatible with androidx `EncryptedFile` (same keyset prefs, AAD = file name), which is
how files from older versions still open — **never change the keyset names or the AAD**.
Writes go to `<name>.part`, are fsynced, then renamed. `fileName` format:
`IMG_<epochMillis>_<8 hex>` / `VID_...` (older: `_<index>`). **All vaults share this one
directory**; separation is DB-level only, and `SecretDao.getSecretByFileName` is global.

**Plaintext never touches disk** except in `VaultCrypto.shareDir` (wiped on vault entry).
Photos are viewed from memory with Glide caches off; videos play through
`MediaPagerAdapter.VaultDataSource` (seekable decryption); thumbnails and video frames go
through `ThumbnailStore` / `VaultCrypto.mediaDataSource`.

**Notes app** — `NoteData` defines every note type (Text, List, Journal, Mind map, Sketch,
Audio), its JSON and its folder. Editors extend `NoteActivity`, which loads, saves on pause
(only when changed), discards abandoned new notes, and owns pin / colour / delete:
`NoteEditorActivity` (text, list, journal; text and journal words are edited as they look through
`RichText` and kept as Markdown, `Markdown`, the same format as the desktop's `Markdown.java` and the web's
`md.js`; `Markdown.repair` undoes the HTML entities 16.1 wrote), `MindMapActivity` (+ `MindMapView`, also the card
preview; an idea may carry a picture from the desktop, `MindNode.image`, drawn above its text with the
desktop's geometry and opened full screen by tapping it once the idea is selected, or the "View picture" button that shows then; `MindNode.sub` is an optional sub-text under the idea; ideas wrap at 180 dp unless the map's
`wrap` is off, and are never cut short; "Add idea behind" inserts a parent), `SketchActivity` (+ `DrawingView`; strokes in `sketch.json`, card in `sketch.png`),
`AudioNoteActivity` (+ `WaveformView`; a recording not here yet is fetched on tap through
`NoteSync.fetch`, since the sync skips notes open in an editor). Lists and mind maps carry `"wrap": false` in
their data when the editor's "Wrap text" (`NoteActivity.wrapText`) is off. A list's `RecyclerView` replaces the
page's scroll view at runtime (`NoteEditorActivity.scrollAsList`), so long lists recycle their rows; the page
above the items and "Add item" are its first and last rows, so `findViewById(R.id.listAdd)` can miss (use the
`listAdd` field). A picture item opens full screen on a tap. In text and journal notes, `RichText.PictureSpan`
draws a `![[IMG_….png]]` line as its picture (not one of `ours()`, so the line stays in the Markdown). **Picture size and place**
(20.0, `PictureLine`, identical on the desktop, `picline.js` on the web, the same `PictureLineTest` cases): `![[name|60%|center]]`,
width a share of the column (10–100, steps of 5; none = as it comes), `left` (default, never written) / `center` / `right`.
Android: a tap selects (outline and handles; dragging a handle resizes, written on release), a second tap offers sizes,
places, move up/down, view and remove. Desktop (`RichBody.Picture`) and web (`ed-text.js`): click selects (handles plus a
bar), double-click views, drag into the words moves it (to a paragraph boundary), Esc lets go. Every reader of a picture line
accepts the suffix (`PICTURE_LINE`, `EMBED`, `PICTURE_ITEM`, `Templates`, `Search`); 19.9 and older show a resized picture
as broken (Android: as its line). Picture changes aren't in the text undo history. `NoteAdapter` draws one card layout for all types.
Long swipes on the notes grid are the secret gestures (left: gallery, right: chat), so there
is no swipe-to-delete; notes are deleted from their options or their editor.
Notes are not in the vault's `.bak` or Drive backups; they sync through the notes account.

**Notes accounts** — optional; signed out, the app is exactly as before.

| Class | Role |
|---|---|
| `Account` | The only Firebase Auth code. Google (Credential Manager) or email + password; email accounts sync only once verified. `@username` is a public handle, never a login. Drive for attachments is authorised separately (Authorization API, `drive.file`). Sign out, delete account. |
| `NoteSync` | Room ↔ Realtime Database (`users/{uid}/notes/{uuid}`), attachments ↔ the user's Drive (`Notes-plus/Attachments/{uuid}/`; the database holds only the manifest). Worker (`NoteSync.Job`, unique `np-notes-sync`, plus a 6 h periodic pull) and a live listener while the grid is visible. |
| `AccountActivity` | Sign-in, verify-your-email, then profile / sync status / Drive / username / sign out / delete. |

Sync rules, all in `NoteSync`: every write bumps `rev` by one (the database rules enforce it);
push is a transaction that only lands on the `rev` it was based on; if the server moved on,
an edit made here replaces it (re-pushed on the server's rev; no conflict copies). (15.1–19.4 made "Conflicted copy" notes on every
pull while an open note had unsaved edits, and the desktop's kept the group's id, overwriting the group note; 19.5
removed them on all three, and a push turns any note whose `groupId` isn't its own uuid back into my own note.)
An open note *is* pushed (what its editor saved, through `saveContent`, which never touches `rev`); it is still
never overwritten by a pull. The web saves 1.5 s after the last change and at once when the page is hidden or
closed; its editor re-reads `rev` before every save. Pull only
overwrites clean notes. A note in `NoteSync.OPEN` (open in an editor, or deleted with Undo still on
screen) is neither pushed nor overwritten, except that an editor with no changes takes a newer
version in place (`NoteSync.takeNewer`); "changed" is measured against what the editor itself
produced after loading (`NoteActivity.markBaseline`), so opening a note never counts as an edit; sync is queued when an editor closes or the app goes
to the background, never while typing. Deletes are tombstones, swept after 30 days.
Files go up and come down for open notes too (only tidying unused ones waits until it's closed; a clean open note with a
newer version waiting in `NEWER` is skipped, or old words would win). One file Drive refuses (4xx) doesn't stop the others;
a lost connection or a full Drive does, is kept in `notes_drive_error` until a transfer works, and is shown once per run
(`NoteFilesTest` on the desktop, against a stand-in Drive: `-Dnotes.drive`). Disconnecting Drive never revokes at Google:
that would end every device's connection.
Mind-map links travel as `linkUuid`, because row ids differ per phone.

**Chat** — `ChatSync` (transport), `ChatStore` (Room). Each chat vault has a 4-character ID;
an address is `@username` + ID, and an empty ID means the main vault, published at
`chatHome/{uid}`. A conversation is `chats/{chatId}` with `chatId` = both `uid_ID` endpoints
sorted (the rules check each member is in the key). Messages are written locally first with a
push key made offline (so a retry can't duplicate), then sent by `ChatSync.Job` (WorkManager,
survives the app closing). Status: waiting → sent → received (recipient's phone fetched it)
→ seen (conversation on screen); "not sent" when refused. `chatIndex/{uid}/{chatId}` (its `at`
changes per message) tells phones which conversations have news; a 15-minute periodic job and
a live listener while a chat screen is open do the fetching. Online only the newest 100
messages per conversation are kept: the sender counts (`count`, a transaction) and deletes the
oldest. No notifications, ever. Messages are not end-to-end encrypted.

`ChatMedia` handles photos, videos and chat backgrounds: each file is encrypted with its own
random key (portable v3 stream), uploaded to the sender's Drive (`Notes-plus/Shared`, via the
notes account's Drive connection) and shared "anyone with the link"; the message carries the
Drive id and the key, so the public link alone is noise. Phones keep only the encrypted copy
(`filesDir/chat_media`); pictures decrypt into memory, videos into `cache/chat_plain` (swept on
entry, deleted when the viewer closes). The sender's trim also deletes its own dropped files.
Nicknames are private (`chatNick/{uid}/{chatId}`); the background is shared
(`chats/{chatId}/theme`: a colour or an image). Chat sends use `ExistingWorkPolicy.REPLACE`:
appending once parked new messages behind a failed run's retry delay.

Photos: `profiles/{uid}/photo` is the account's (Google `{url}` until a custom one is set,
from `AccountActivity`); `vaultPhotos/{uid}/{ID}` a vault's own (readable by ID only, never
listable). A peer's photo resolves vault photo → account photo (`ChatSync.applyPhotos`).
Changing a vault's ID retires the old one with `renamedTo`, so messages to it still arrive
(`ChatVaults.reached`), and writes `chats/{chatId}/alias/{uid}` so the other side shows the new
ID (`peerShown`). The lock screen background set from chat settings is the same setting as the
gallery's on purpose: one lock screen look, or swiping both ways would reveal two spaces. The
chat list background is per vault, this phone only, encrypted with the device key.

**Group chats** (`ChatSync.createGroup` / `addToGroup` / `leaveGroup`): `groupChats/{gid}` with
`meta` (name, owner), `members/{uid}` = {code, name}, `size` (≤ 20, the rules cap it), `messages`
with per-member receipts `rcv/{uid}` and `seen/{uid}`. Locally `chatId` = "g_" + gid and
`ChatSync.path()` maps any conversation to its node. Group index entries carry `gid`, because the
rules can't cut it out of the key. A message shows "received"/"seen" once every other member has.
The group's owner can remove members (`ChatSync.removeFromGroup`); removed members keep what
their phone has but are refused from then on. **View once**: photos and videos sent with
`media.once`; the recipient sees no preview, opens it in `ChatMediaActivity` (always
`FLAG_SECURE`, closed on leaving), and `ChatSync.markOpened` drops their copy and writes `opened`
(per member in groups); once everyone has opened it, the sender's phone deletes the file from
its Drive. The sender keeps no viewable copy either.
**Voice notes** record AAC in `cache/chat_plain`, travel like any chat media (encrypted, by link)
with their waveform in `media.wave`, and play from a temporary decrypted file.
**Playback** of recordings and voice notes goes through `AudioPlayback`: WAV (what the desktop
records) streams into an `AudioTrack`, because `MediaPlayer`'s WAV support varies by phone;
everything else uses `MediaPlayer`. Decrypted desktop voice notes are named `.wav`, not `.m4a`.

**Group notes** (`GroupNotes`): any note but audio, shared with up to 20 people, at
`groupNotes/{id}` (owner, members {uid: username}, size, `note` in the same shape as my own
notes). `NoteSync` pushes and pulls them like my own, just at that path; `groupIndex/{uid}/{id}`
(`at`) announces changes and drives the live listener. Sharing turns a note into a group note
under its own uuid and retires its personal copy online. Deleting one here means leaving it;
being removed keeps it here as my own note. Group note files are encrypted and shared by link
(manifest entries carry `key`), so members without Drive still get them.

**Due dates** (`Due`, the same logic as the desktop's `Due.java` and the web's `due.js`, kept in step by
the identical `DueTest` cases): a list item may carry `due` ("YYYY-MM-DD", a calendar day, never a
timestamp), `time` ("HH:mm") and `repeat` (`daily`, `weekdays`, `weekly:1,3,5` with 1 = Monday, `monthly:9`).
Ticking a repeating item keeps it ticked and moves `due` to its next day; when that day comes it shows
unticked again (`Due.rollover`, applied on display by the editor and the card, saved only with the next
real edit, so devices never push just for it). Set from the clock on the item being typed in (a pill
under the item once dated) through `sheet_due.xml`; cards show a small clock tag (`NoteAdapter.bindDue`).

**Reminders** (`Reminders`): a dated list item (`Due.remindable`: words, a day, not done, or a ticked repeating one)
notifies at its time, or 9:00 (`Due.remindMinute`). Android: one exact alarm (`USE_EXACT_ALARM`; `setAndAllowWhileIdle`
when exact alarms aren't allowed) for the soonest, re-set from `ChecklistWidget.refresh` (every list save, pull and tick),
`MainActivity.onResume`, boot, clock/time-zone change and update; `reminders_shown_until` in app prefs keeps any from
showing twice (or from before, beyond 12 h). Never from locked, hidden, archived or template lists. The desktop's
`Reminders` checks every 20 s while running (a tray notification and a toast); the web's `reminders.js` while open (a
service-worker notification, `notificationclick` in `sw.js` opens the list). The card tag (`Due.urgent`) is the soonest
by day, then time. The widget providers are exported (some launchers list only exported ones); ticks go to the private
`ChecklistWidget$Tick`. Xiaomi's HyperOS picker can hide other apps' widgets entirely, so both can also be placed from inside
the app (`ChecklistWidget.pin` / `NewNoteWidget.pin`, `requestPinAppWidget`): a list's ⋮ "Add to home screen" and the
notes menu's "Add a widget…". A pinned list widget takes its list from `widget_pending_list` (2 minutes) or from
`ChecklistWidget$Pinned`, the launcher's callback. Both providers carry `previewLayout`/`previewImage`.

**Templates** (`Templates`, the same as the desktop's `Templates.java` and the web's `templates.js`): a
note of my own with `template` set, off the grid except under the Templates chip (shown only when one
exists), offered under "From a template" in the New sheet. "Save as template" copies a text, list, journal
or mind map note (never locked, group, sent or received); `Templates.fresh` is what both the template and
each new note start as: ticks cleared, one-off days dropped, repeats on their first day from today, a
journal on today with no mood, no pictures. `template` travels only in my own notes (dropped from group
copies) and needs its line in `database.rules.json`. The desktop and web also have Ctrl+K (`Palette` /
`palette.js`), never over the hidden spaces.

**Search** (`Search`, identical on the phone and the desktop, `search.js` on the web, the same `SearchTest`
cases): while the search box is open, every note (archived and templates too, never hidden ones) is searched
for every word typed, in any order, in its title and `content` (which already holds list items, mind-map
ideas and sub-texts, journal words); locked notes by title only; matching titles first, then newest. The
filter chips become Type / Colour / Folder / Has pictures / Has dates; cards mark the words and show a line
around the first match (`Search.snippet`), which replaces a text or journal card's usual preview.

**Links between notes** (`NoteLinks`, identical on the phone and the desktop, `notelinks.js` on the web,
kept in step by the same `NoteLinksTest` cases): `[[Title]]` / `[[Title|words]]` kept literally in a note's
words and list items (never `![[…]]`, which is a picture); matched by title ignoring case, newest note wins;
templates and untitled notes can't be targets. `RichText` draws them with `LinkSpan`, which is deliberately
not one of `ours()` so it never reaches the Markdown; a tap shows an Open/Create bar (`NoteActivity.showLink`);
`LinkSuggest` offers titles after `[[`. `NoteActivity.loadLinks` fills `linkNotes` and the "Linked from"
row (backlinks also count mind-map ideas linking by uuid); saving a new title renames `[[Old]]` in my other
notes (`renameLinks`), unless another note still has the old title. The desktop opens links with Ctrl+click
(no colouring: a style in `RichArea` would be saved); the web draws them with the CSS Highlight API.

**Import / export** (`Interchange`, identical on the phone and the desktop, `interchange.js` on the web,
kept in step by the same `InterchangeTest` cases; `ImportExport` is each app's pickers): reads Google
Keep Takeout JSON, Apple Notes `.html`/`.txt`, Markdown folders (front matter, first `# heading`, task-only
files become lists with `📅`/`⏰`/`🔁`), pictures by path, name or data URI; writes a zip of Markdown
(`Archived/`, `Templates/`, folders as folders, `attachments/`, locked notes listed in `Not exported.md`)
that reads back with every type. A note already here (same title and words, pictures ignored) is skipped.
No `String.join`/`repeat`/`java.util.Base64` in it: Android 7 lacks them.

**Hidden notes** (`NoteEntity.hidden`, synced like `template`, needs its rules line): "Hide" in a note's
options takes it off the grid, search, folders, templates, link suggestions, backlinks, Ctrl+K and widgets.
Pulling the grid down at the very top and holding 1.2 s (`MainActivity.showHidden`; desktop: scrolling up at
the top for a moment; web: either) shows only them, until Back, the up arrow, or leaving the app
(`onUserLeaveHint`). It's described in `docs.html#hidden-notes` and on `private.html`.
**Their lock** (`HiddenLock`, the same on the desktop, `hiddenlock.js` on the web, kept in step by the same
`HiddenLockTest` vectors): like the chat space's, the first lock is the main lock at that moment (Android: the gallery's
main vault, hashed then; desktop: remembered when the gallery is unlocked there; web: none, so it asks), or the
account's if another device set one; after that it's their own ("Change lock…" in the hidden view, plus a one-time
"Give hidden notes their own lock?"). Stored only as `h1:<salt>:<hex PBKDF2-HMAC-SHA256(type + ":" + value, salt,
210000, 32)>` (pattern values are the dot ids run together), locally and at `users/{uid}/hiddenLock` = {type, hash, at}
(its rules line); the newest `at` wins (`HiddenLock.settle`, the same cases on all three), read on every sync and before the
lock screen. An inherited first lock has `at` 1, so it never beats a chosen one; the copy here also keeps the `uid` it belongs to. The pull opens `UnlockActivity` with `REALM_NOTES` (desktop: `UnlockView(Runnable)`),
which shares the one lockout; the web counts its own wrong tries.

**Hidden on every device** (`HiddenNotes`, the same on the desktop, in `sync.js` / `hidden-rules.js` on the web, the same
`HiddenNotesTest` cases): my own notes carry `hidden`; a group or received note's is at `users/{uid}/hiddenShared/{uuid}` = true
(its rules line; never in the note, never dirtying it). What was chosen here and isn't online yet is *pending* (`hidden_pending`);
only that overrides the account's answer, so an edit pushed over a newer rev takes the account's `hidden` instead of undoing it.
Always hide through `HiddenNotes.set` (web `sync.setHidden`), never the DAO. A device's first sync with this re-reads every note once
(`notes_hidden_synced_<uid>`): versions before hidden notes stored them as plain, in step. The pull is a finger (phone, web), or the
mouse pressed and dragged down, or the wheel up at the top (desktop, web).

**Bin** (`Bin`, the same on the desktop, `bin.js` / `bin-rules.js` on the web, the same `BinTest` cases): deleting one of my own notes
sets `trashed` (ms), which syncs with the note like `hidden` (its rules line). `NoteDao.getAllNotes`/`getAllDirect` and the desktop's
`NoteStore.all()` leave them out (web: filter `trashed` wherever `deleted` is filtered); `getBin`/`binned()` read them. Kept
`Bin.days` (0 = off, 14, 30 default, 90, 180), one setting per account at `users/{uid}/bin` = {days, at}, newest wins; signed in, only a
sync sweeps, after reading it. Removing for good is the old tombstone. Binning wins over an edit made elsewhere but keeps its words.
Share links and sent copies come down when a note is binned. Group notes are left and received ones removed as before. Hidden notes'
bin shows only inside the hidden view. **Renew list**: `Due.untickAll`, shown while anything is ticked.

**Desktop tabs** (`NotesApp.Win.tabs`, `TabBar`): each window holds one or more screen stacks; the bar is at the very bottom, only with
two or more, and never while a hidden space is open (no switching away from one). Anything walking a window's screens must use
`Win.all()`, not `stack`. Ctrl+T, Ctrl+Tab, Ctrl+W, middle/Ctrl+click a card; dragging a tab out makes a window or joins another.
**Settings by category**: the account, gallery and chat settings are each a `SettingsPane` on the desktop (a sidebar, icons only under
720 px) and a `SettingsPages` on Android (a list whose rows open a page; a sidebar from 600 dp; the pages are the layout's `page…` groups).
A new setting goes in a category's page. `SettingsPages.EXTRA_PAGE` opens one directly.
**Jobs in the background**: "Do in background" on a sync, backup or restore leaves a label bottom right (desktop `BackupFlows.Running`, one
job at a time; web `progressDialog(title, true)`; Android `SyncWorker.watch`). Outside the vault it started from it only says "Finishing up…".
Leaving the vault mid-job closes its screens at once but the key stays until the job ends (`Vault.working`; web `wipe`): zeroing it sooner
would send Drive files under a blank key. The web offers it only once the backup's key is settled, since re-keying rewrites every item.
**Desktop startup** (`release/startup.py`, run by both package scripts): the app, its libraries and JavaFX are one Java module, `notes.plus`,
inside the packaged runtime, and the runtime's CDS archive holds the classes a real start loads. An archive for an ordinary jar works only in the
folder it was made in (JDK 21), so it would do nothing once installed; the script checks a moved copy with the original gone and fails the build
otherwise. A new library with `META-INF/services`, or a new JDK module, goes in its `MODULE` text (and `--add-modules`). Tests and the IDE still use the classpath.
**After the last window closes** (desktop, 22.7): `Background` keeps the process (implicit exit is off; every way a window closes ends in
`Win`'s `setOnHidden`) while `NoteSync.waiting` counts notes, or `VaultSync` / a backup job runs, with a popup and a tray icon; then `end()`, or, with
"Keep Notes+ ready" (`keep_ready`, off by default), it waits. So `NotesApp.stage()` can be null, and a window can open again in the same process: whatever a
screen observes, it must stop observing in `onDestroy`. `VaultSync` backs up when a vault is left, only if `CloudBackup.changed()` (a hash of what the last backup
carried), and counts as a job in `Vault.working`, which holds the key. An update calls `Background.leave()`. A start shows the empty window first and `fill()`s it after; the grid puts up `FIRST_CARDS`, then the rest.
**Desktop Editor**: `TextEditorView` is one file on a RichTextFX `CodeArea` (only the lines on screen are laid out), in a `MainView` tab of its own;
`NotesApp.openInEditor` finds or makes the tab, and such a tab doesn't read the notes until they're shown (`MainView.asleep`). What's open, unsaved text
included, is in `editor/<id>.json` (`EditorDrafts`, this computer only) and back at the next start: closing the last window never asks, closing a tab
(or one of several windows) does. Saving asks when the file's hash isn't the one it was opened with (`base`).
**Line spacing** (23.1, all three): wrapped lines sit close and every Enter leaves room under its line, whatever the spacing chosen, so the two never look alike. Android: `RichText.GapSpan` over the
whole text plus the multiplier (`note_leading`, 1.1); desktop notes: `RichArea.paragraphStyle`'s bottom padding plus `note_leading` px (1); desktop Editor: `styles.css`, at Notepad's 11 pt (`-fx-bounds-type: logical`,
or RichTextFX rounds each line up by a fifth); web: `.rich-text` in `app.css`. JavaFX 23 has no letter spacing.
**Dragging text** (desktop, 23.3): `TextDrag`, filters on each window's scene for every `TextInputControl` and RichTextFX area, neither of which drags selections out by itself: moved within its field, a plain-text copy anywhere else
(Markdown between notes), never removed from a note because another program took it. A new window scene must call `TextDrag.attach`. Real drags were tested under Xvfb with JavaFX's `Robot` and a second process.
**Desktop line numbers**: the Editor's are RichTextFX's; a text note linked to a file (`FileLinks`) shows its file's, drawn by `RichArea.beside`
and counted by `RichBody` (a picture is one line). Ctrl+L in both is `LineNumbers.ask`. No other note shows them.
**Desktop mind maps**: `MindMapTools` is every key and action, for `MindMapEditor` and an Ultimate note's map alike; `NotesApp.onKey`
lets a focused embedded map have Ctrl+Z/Y/zoom before the editor.

**Widgets**: `ChecklistWidget` (+ `ChecklistWidgetService` rows, `ChecklistWidgetConfig` picker) shows one
list, chosen by uuid in app prefs, ticked from the home screen through `Due.tick` and saved like the app
(skipped while that list is open in an editor); locked, hidden or deleted lists show only "This list isn't
available". `NewNoteWidget`: note, list, journal, recording. Both use `widget_*` drawables without theme
tints (a launcher can't resolve `?attr`), and `ChecklistWidget.refresh` runs after list saves and pulls.

**Filing** (`NoteFolders`): `archived` hides a note everywhere but the Archived filter; `folder` is a
name (≤ 100) and a folder exists while a note is in it (empty ones made on a device are remembered in
its prefs, `note_folders`). Both travel only with my own notes (`users/{uid}/notes`, `Remote.mine`),
never in a group or sent note's copy. A list item that is just `![[IMG_….png]]` is a picture
(`TodoItem.picture()`), the same embed line as pictures in desktop/web text notes.

**Vault Drive sync**: a new restore point keeps everything the newest one held (`Snapshot.settle` →
`mergeFrom`) except what was deleted, and `CloudSync.pullThenPush` ("Sync now", and at every start when
`vault_sync_on_start` is on) brings down what the backup has before backing up. **Deletions** (19.9, restore
point `formatVersion` 3): `removed` = {fileName | "album:"uuid | "vault:"uuid → removedAt}, kept 60 days. Deleting
here (`VaultMedia.remove`, album and vault deletes) records a mark in `VaultMarks` (app prefs `vault_marks`), sent
with every push until three backups have carried it; a pull erases what `removed` names (`VaultMedia.erase`, no
mark) and never downloads it. Restoring an older point by hand marks what it brings back as revived, which takes
it out of `removed`. A 19.7 device pushing drops `removed`, so every device needs 19.9. **Lock sync** ("Sync vault
locks across devices", `vault_sync_locks`, off by default, per device): vaults carry `lockChangedAt` (snapshot
`lockAt`); on, the newest lock wins both ways; off, a push carries the backup's lock forward and a pull never
changes one here. The same rules, and `SnapshotSettleTest`'s cases, are in the desktop's `Snapshot`/`VaultMarks`
and the web's `vault-rules.js` (`app/tests/vault-rules.test.mjs`).

**Sync speed and state** (Android 22.7, desktop 22.9: `CloudBackup` works the same way, with `CloudBackupTest` against `StandInDrive`): `DriveStore.look` finds
the folders and the three lists by searching once a day and pins their ids (`drive_folders`); every other sync asks for the three lists by id (`lookAtPinned`), because Drive's search can
answer with old checksums for a while and once hid another device's backup. Of two folders with one name the newest wins. Without checksums a change made elsewhere can't be seen, so `unchanged` is false then. The lists are
checked again just before they're written (`changedMeanwhile`): if another device wrote meanwhile, theirs is read and joined, or the next sync does it (`drive_matched` cleared). A document whose checksum matches the copy in `filesDir/cloud_docs` isn't downloaded. `CloudSync.unchanged` (a hash of this
phone's vault and those checksums, `drive_matched`) ends a sync there when nothing changed; anything new that a restore point carries must be
in `state()`. Files move `LANES` at a time (shared state under `synchronized (index)`). No restore point is written when it would equal the newest
(`Snapshot.sameContentAs`; one made by another device is compared without that device's wallpapers, lock screen and vault names, or two devices would each save after the other). Writes that don't need each other go together, the snapshot list last (nothing exists until it names it); a new store's keyring goes first, and it's rewritten only when this device's locks changed.
"Backed up" in Settings is the newest point's items; the rest of `objects_index.json` is "Also kept for older restore points".
Tidying (aged-out points, unused objects) is `CloudSync.tidy`, its own daily work 15 minutes after a sync, never while someone waits. A refused sign-in is
`DriveStore.AuthException` at once (it extends IOException in Google's library and used to be retried in silence). `SyncWorker` keeps the reason
in `drive_problem`, shown in Settings and the gallery; `drive_backup_wanted` outlives a failed run; the keyring has its own queue. Screens draw
from `CloudSync.known` first and ask Drive after. `SyncLog` (`sync.log`, never item names, locks or accounts) is what to ask for when a
sync misbehaves. `CloudSyncDeviceTest` runs the whole engine against `StandInDrive` on an emulator (it wipes the vault).

**Sharing into the vault** (22.8, Android): `ShareToVaultActivity` ("Notes+ vault" in the share menu, exported; its switch is in the vault's Security page) takes only
media `content://` addresses that aren't our own, passes them with their read right through `UnlockActivity` to `SecretGalleryActivity`, which asks for the album and imports
like a picked file. `VaultMedia.mediaStoreUri` finds the original behind another app's provider, to offer removing it.

**On the PC** (23.3, `VaultShare`): "Notes+ vault" on a photo's or video's right-click menu (HKCU `SystemFileAssociations`, one file: Explorer starts a command verb once per file) and in Send to (all of them in one start);
on Linux a Files/Nemo script and a Dolphin service menu, never a MIME handler (it could become the default viewer). The app puts them there itself for this user (`updateLater` at every start, once the lock is set; `share_menu`), so the ZIP and
AppImage have them; `Setup.unregister` takes them out. They start `Notes+ --vault <files>`, handed over by `Instance`; `NotesApp.shareToVault` uses the vault that's open or asks for a lock, and `GalleryView.takeShared` asks for the album.

**Dates and leaving the vault** (23.0, Android's screens only): Android takes a photo's date from its EXIF only with a time zone (or a GPS time) in it, and otherwise needs the file's own time
to be near; left at "now", the photo moved to today. So `VaultMedia.keepDate` sets the file's time on every copy that leaves (moved back or shared). A photo or video whose date was changed by hand (viewer → Details →
"Change date…", `SecretEntity.dateEditedAt` > 0) also gets it written inside the copy (`MediaDate`: EXIF saved for JPEG/PNG/WebP, overwritten in place for HEIC, `mvhd` for MP4/MOV); any other leaves byte for byte as it came, and
the vault's file is never touched. It syncs as the media record's `dateAt`, the newest change winning (`Snapshot.settle`/`apply` on the phone and the desktop, `settle` in `vault-rules.js` and `apply` in `vault-sync.js` on the web). `VaultActivity.askWhereTo` asks
where items go: `VaultMedia.originalDir`, or an album of the phone's. Importing needs `ACCESS_MEDIA_LOCATION` (asked once), or Android strips the place from what we read. `MediaDateDeviceTest` checks all of it against Android's own gallery.

**Vaults kept on one device** (`LocalVaults` on both apps, `localOnly` in `vault-store.js`): a per-device set of vault uuids
(never the main one). `Snapshot.keepOut` (web `keepOut`, the same `SnapshotSettleTest` cases) leaves them out of what is captured and
of what a pull brings, and drops their keys from a point's `removed`, so a sync never erases them; uploads, keyring wraps and
wallpapers skip them too (a .bak doesn't). "Remove it there" adds `VaultMarks` removals for all they hold; syncing again revives them.
Deleting in such a vault marks nothing. Chosen with a switch per vault, "Vaults that sync", in the main vault's settings on all three. Any new code that applies or captures a point must call `keepOut`.

**The vault on the web** (`app/js/vault-*.js`, reached by the same left-swipe gesture; `gallery.js` is its
entry): the desktop's vault in a tab. First open asks "Google Drive" or "Only in this browser"; with no lock yet
(local, or a Drive account with no backup) a lock must be set before anything else; an existing backup opens with
its backup password or a vault lock and brings its vaults and locks. Stored in IndexedDB v2 (`vaults`, `secrets`,
`albums`, `vaultData`); items and thumbnails in the backup's own v3 format under the data key (byte-compatible
with `Portable`/`VaultCrypto`, checked both ways), so they go to and from Drive as they are; lock values encrypted
under the data key, each vault's wrap of it keyed on its lock. `vault-sync.js` is the desktop's `CloudBackup`
(settle key, upload, index merged on save, restore point, pull) with its own Google token in memory; it never
deletes anything on Drive (the apps collect garbage) and never writes an empty keyring. **Where it's described:** everywhere, plainly,
how each space opens included: GitHub release notes, the website's `private.html` (a showcase page the home page links to) and
`docs.html#private`. Only inside the apps do the gallery and the chat never mention each other.

**Ultimate notes** (type `ULTIMATE`, `Ultimate.java` identical on the desktop, model.js `blocks`/`blocksContent` on the
web, the same `UltimateTest` cases): `data` = `{"blocks":[…]}`, each block the data of the type it borrows plus `id`/`kind`:
`text` (`md`, pictures as `![[…]]` lines), `list` (`items`), `mindmap` (`nodes`/`links`, `h` = height 160–1200, default 320),
`audio` (`recordings`), `day` (`day` midnight ms, `mood`); unknown kinds are kept as they are. Any block may carry
`indent` (0–4, `Ultimate.indent`): "inside" a list item = the list split after it, the element indented, the rest
of the list after it (neighbours of the same kind and depth merge back, `mergeAt`). A mind-map idea may carry `blocks`
(`MindNode.blocks`, raw JSON kept by `NoteData` on all three, so no editor drops it): its own page, opened in a panel
(web side sheet, desktop dialog, Android bottom sheet) that is a non-root `UltimateBlocks`/`column`, to any depth; the
map draws a badge (`Ultimate.insideSummary`) and its tap opens it. One page, no frames: an element's handle (hover;
Android a faint ⋮⋮) nests, moves, adds below, removes; "/" alone on a line opens the kind menu and splits the words
there (`RichBody.split`, Android `RichText.splitAtLine`). `content` includes what's inside ideas. `content` is every block's words
as Markdown (`- [ ]` items, `- ` ideas, `🎙` recordings, `### <English day>`), which is what search, cards, links and older
versions read (they open it as a text note and never touch `data`). The first block is always text; empty text blocks after
it are dropped on save. Android: `NoteEditorActivity.setUpUltimate` hides `body` and hosts `UltimateBlocks` (its `rich`
follows the text block in use; undo snapshots the whole blocks JSON); the add bar sits above the formatting row. Desktop:
`NoteEditorView` hosts `UltimateBlocks` (its `body` follows the words in use). Web: `ed-ultimate.js` embeds the real list,
mind map and audio editors with a sub-context each (`noDates`: no due dates in its checklists). No templates, reminders or
widgets from them. `NoteLinks.renamed` renames inside text, list and mind map blocks. The `type` pattern in
`database.rules.json` must include `ULTIMATE`, or pushes are refused.

**Mind map colours**: `MindNode.color` is the idea's *branch* colour (its lines and outline, inherited
downwards; on a central idea, its first-level branches), `MindNode.fill` its own colour, filling it (a central
idea is yellow without one). Maps from before 19.0 coloured a central idea with `color` only: `NoteData.mindMap`
reads that as its `fill`, and a central idea with a `color` always writes `fill` (even 0) so it isn't read again.
Words on a filled idea are black or white by its brightness. Same on the desktop and the web (`mindmap-draw.js`).
The desktop also selects ideas together (Ctrl+drag, Ctrl+click) and acts on them at once (`MindMapCanvas.group`).
**Mind maps** may have several central ideas (`parent < 0`); each is the top of its own tree and
never becomes another's idea (`roots()`, `rootOf()`, `canRemove()`); tidy stacks the trees.
**Theme** (`AppTheme`, `app_theme`): system / light / dark via `AppCompatDelegate`.

**Share links** (`ShareLinks`): `links/{token}` (read by anyone with the token, never listable) holds
a note's words and structure; `users/{uid}/links/{uuid}` = token, and every push of that
note republishes it (deleting or locking it takes the link down). Its pictures (23.2, not videos) are at `linkFiles/{token}/{key}`, JPEG data URIs of at most 1280 px made by
`ShareLinks.small`, listed in `links/{token}/files`, readable only while the link exists; `publishPictures` runs once per sync for every link (skipping open notes). Not on Drive: it refuses
downloads asked for by another site's page (403 on `Sec-Fetch-Site: cross-site`), and the web's key has no Drive. Deleting the account takes every link down first (`stopAll`). The web opens it at
`/app/#/s/<token>` without an account. Group notes have invite links instead:
`groupInvites/{token}` + `groupNotes/{gid}/invite`; the rules let a signed-in person add themself as a
member (with `joins/{uid}` = token, size + 1) only with a valid token. Joining happens on the web
(`/app/#/j/<token>`); the apps pick the group up through `groupIndex`.

**Sent notes** (`SentNotes`): one of my notes sent to people by username, read-only for them
(not a group note; a note is one or the other). Online `sentNotes/{uuid}` = `from`, `fromName`,
`to` {uid: username}, `note` (my note's shape, its files encrypted by link as `sentMedia`). Only
the sender writes it: after each of my edits syncs, `NoteSync` publishes it there and bumps
`inbox/{uid}/{uuid}` ({at, from}) for every recipient; `users/{me}/sent/{uuid}` tells my other
devices it's sent, so their edits are published too. Recipients get a row with `sharedFrom` =
my @username (shown on the card and under the "Shared with me" filter); it is never pushed
(`dirtyNotes` skips it), editors open it read-only (`NoteActivity.lockForReading`; pin and colour
stay local choices), and it offers "Save a copy" and "Remove" (which takes them off `to`). When
nobody is left on `to`, or I delete the note, it comes down. Sign-out removes received notes.
People for notes are resolved by username only (`ChatSync.resolvePeople`), never through chat.

`ChatVaults` owns the vaults across the account's phones:
- Chat locks are stored as `h1:<salt>:<PBKDF2 hash>` (here and online), never plainly; unlock
  derives once per salt, off the main thread (`ChatVaults.find`).
- Definitions sync through `chatVaults/{uid}/{ID}`: newest `updatedAt` wins, deletions and
  retired IDs are tombstones (an ID is never reused). Exactly one main vault: if two phones made
  one each, the older wins and the other's conversations move into it (`settleMain`).
- A conversation's address never changes (`chatId` embeds the IDs), but it can be filed under
  another vault: `chatPlace/{uid}/{chatId}` = ID. Every phone files it there; the other person
  sees nothing. Changing a vault's ID records its conversations as moved to it.
- A phone's chat vaults are bound to the first account they synced with (`chat_account`); with
  another account signed in, chat stays local.
- One writer per vault: `ChatVaults.Session` holds a lease at `chatSessions/{uid}/{ID}` while a
  chat screen of that vault is visible (renewed every 15 s, stale after 45 s, released 2 s after
  the last screen leaves). A second phone reads only: banner, no compose / new chat / changes /
  "seen", and polls instead of listening (list every 5 s, conversation every 2 s). Offline, a
  phone stays writable; its messages just queue.

`database.rules.json` (deploy with `firebase deploy --only database`) is the security model:
per-uid read/write, verified email or Google only, typed and size-capped fields, atomic
username claims. Change it together with `NoteSync.toRemote`, or writes start failing.

**Screen flow**

```
MainActivity (notes)
  ├─ long LEFT swipe, held 2s   →  UnlockActivity                (gallery realm)
  │     matches a gallery vault →  SecretGalleryActivity (vaultId extra)
  │                                  ├─ MediaPagerActivity  (view/share/fav/album)
  │                                  └─ GallerySettingsActivity (vaults, backup, Drive)
  └─ long RIGHT swipe, held 2s  →  UnlockActivity + EXTRA_REALM = REALM_CHAT
        matches a chat vault    →  ChatHomeActivity (vaultId extra)
                                     ├─ ChatActivity          (one conversation)
                                     └─ ChatSettingsActivity  (ID, lock; main: vaults, auto-lock)
```

**Two hidden spaces that never mention each other.** The gallery and the chat space share the
lock screen (identical on purpose) and one persisted lockout, but nothing else: separate vault
tables, separate auto-lock and last-active prefs (`SecurityHelper` keys suffixed with the
realm), and no screen, string, setting or backup of one refers to the other. The first chat
vault is created on the first right swipe with the gallery main vault's lock *at that moment*
(`ChatSync.ensureMainVault`); after that the locks are independent, and the chat space suggests
a lock of its own once. Keep it that way: never add a link, count, hint or shared setting
between the two.

Two vaults can share a lock: `lockInUse` guards one device, but a vault made on another arrives with its own. So the lock screen (all three apps) collects every match and asks
which to open; settings say "Same lock as …". Never go back to opening the first match: it hid a whole vault, a different one on each device.

`UnlockActivity.EXTRA_VAULT_ID` is the extra that carries the unlocked vault through
every downstream screen. **Every vault screen extends `VaultActivity`**, which sets
`FLAG_SECURE` (unless that space's "Allow screenshots" switch is on: `SecurityHelper.applyScreenProtection`, per realm), reads `vaultId`, and enforces auto-lock on resume (relocking via
`MainActivity.EXTRA_RELOCK`). Call `expectExternalActivity()` before launching a picker,
share sheet or sign-in, or returning from it will lock the vault. Unlock failures and
lockouts are persisted (exponential, 30 s → 1 h).

**Backup / sync** — long jobs (Drive backup, local backup, local and Drive restore) run in
`SyncWorker` as foreground work with a progress notification and Cancel; screens only watch
them with `SyncWorker.watch`. Passwords go to the worker in memory (`SECRETS`), never in
WorkManager input data, which is persisted. Two formats with different properties:

- `BackupManager` — local `.bak`: `NPBK|03|keyring|v3 payload` of a zip (snapshot.json +
  media/ + backgrounds/), streamed both ways. Carries its own keyring, so it opens on a new
  phone. Still reads v1 (old main-lock) and v2 (migration screen) files. Not incremental.
  Restore goes through `Snapshot.apply`, the same code as a Drive restore.
- Drive — a content-addressed object store under
  `Notes-plus/Saved-Notes/Cloud/Remote/Backup`. Vault media is write-once, so `fileName` is a
  sound immutable object key and a backup uploads `local − alreadyStored` only. 5 GB stored
  plus 300 MB new means 300 MB moves.

  | Class | Role |
  |---|---|
  | `DriveStore` | Drive API: escaped queries, folder-id cache, retry/backoff, typed auth/quota errors, plus encrypted JSON document I/O. Reads never mutate. |
  | `ObjectIndex` | `objects_index.json` — the stored inventory. One API call replaces a per-object existence check. |
  | `Snapshot` | One restore point: a manifest referencing objects by name, containing no bytes. Lists only objects actually stored. `apply()` writes one back. |
  | `CloudSync` | plan / backup / restore / retention / GC / legacy re-key. Every mutating op holds one process-wide lock; the index is checkpointed every 20 files / 60 s. |
  | `SyncWorker` | Debounced unique work (`np-drive-sync`), network constraints, real progress, foreground promotion (deliberately generic notification). |
  | `DriveSetupActivity` | The one setup question, shown once after sign-in. |
  | `SyncChoiceActivity` | Device-vs-store conflict, shown only when the baseline is empty. |
  | `BackupMigrationActivity` | Three routes off the pre-7.50 payload format. |

  Settings owns the status card ("To upload: N items - X MB"), the progress bar fed by
  `WorkManager` progress, and the restore-point list with pinning.

**Crypto** — `VaultCrypto` is the vault's only crypto code; the notes app's one exception is `NoteLock`
(locked notes: PBKDF2 key from the note's own PIN/password/pattern, AES-GCM envelope in `data`,
`content` emptied; byte-compatible with the desktop's; unlock lasts `note_unlock_minutes`, set on the
Account screen; editors seal before every write in `NoteActivity.save`). Payloads are encrypted with a random
**Vault Data Key**; a lock value (or the optional **backup password**) only *wraps* that key in
`keyring.json`. With a backup password set it is the *only* wrap, because a 4-digit PIN falls
to an offline guesser in minutes (PBKDF2 at 210k: ~180 ms/guess on one desktop core). Changing
a lock rewrites ~200 bytes and touches no media. Envelopes: `NP|03|keyId` + Tink segmented
stream with the header as AAD (written now); `NP|02` single-shot GCM and v1 (lock-derived, no
magic) are read only. PBKDF2 falls back to a direct implementation on API 24/25.

**Self-update** — `Updater` polls `version.json` on GitHub `master` (at most every 12 h, from
`MainActivity.onResume`), downloads only after the user agrees, and `Updater.DownloadReceiver`
accepts only its own download id. The APK must match package, advertised `versionCode`, the
installed signing certificate, and `sha256` from `version.json` when present (add it to every
release). Install is offered from the foreground; it is never launched from the background.

## Conventions

- Package is flat: every class sits in `org.flexstudios.notes.plus`. Keep it that way.
- Views via `findViewById`; no view binding, no data binding.
- Background work: `AppDatabase.IO`. `NoteEditorActivity` keeps its own single thread on
  purpose (an insert must land before the update that follows it).
- Adapters call `notifyDataSetChanged()` (except `NoteAdapter`, which is a `ListAdapter`).
- `SecurityHelper` is the single accessor for both preference stores:
  `getAppPrefs()` (plain `app_prefs`) and `getEncryptedPrefs()` (`secret_prefs`).
- Decrypted media only ever goes to `VaultCrypto.shareDir`, swept on vault entry.
- Dialogs: always `MaterialAlertDialogBuilder` (themed by `ThemeOverlay.App.Dialog`); text
  input through `Prompts.text` / `Prompts.field`, progress through `Prompts.progress`. Never a
  bare `EditText` in a dialog, never `ProgressDialog`.
- **The vault never touches Firebase**: no vault class imports `Account`/`NoteSync`, and
  neither of them reads `secrets`, `vaults` or `albums`. No Firebase Analytics, Crashlytics
  or Remote Config: automatic screen reporting would name the vault's screens.
- The vault's Drive backup keeps its own legacy `GoogleSignIn` account; notes attachments use
  `Account.driveEmail` through the Authorization API. Never merge the two.
- Every local backup is read back and verified (`BackupManager.verify`) before it is reported
  as saved; Settings → Restore → "Check a backup file" runs the same check on any `.bak`.
- The grid and the viewer load the whole filter as light `SecretItem` rows (`SecretDao.galleryRows`
  etc., one indexed query) and only thumbnails are lazy. The grid diffs every change through
  `AsyncListDiffer`: call `loadGallery(false)` after a mutation, never `notifyDataSetChanged`.
  Selection is by file name. Grid touch behaviour (pinch columns, drag-select, fast scroller)
  lives in `GalleryGestures`. Deletes are deferred behind an undo bar and committed in `onStop`.
- Thumbnails live in `filesDir/thumbs2` (512 px, EXIF-upright). Bump the directory name to
  regenerate them all; never write them anywhere else.

## Version bookkeeping

`app/build.gradle.kts` (`versionCode`/`versionName`), `version.json`, and the git tag must
be bumped **together** — the in-app updater compares `version.json`'s `versionCode` against
the installed one, so a stale build file makes every user appear up to date.
Released: 58 / "23.2" everywhere (build file, `version.json`, desktop `pom.xml`, the web's `VERSION`, `?v=` and `sw.js` cache; tags `v23.2.0` Android, `v23.2` desktop), then 23.3 for the desktop alone (tag and GitHub Release `v23.3`; Android and the web stay at 23.2). 22.8 was Android alone. Android 22.5 and 22.6 were never published (its sync and speed work is in 22.7). The next release bumps them all again (`version.json` last; it may carry `web.versionName`, which the web app compares with, so an Android-only release doesn't prompt the web).
16.1 was never published (its APK was never on R2); 16.4 follows 16.0.
From 11.0 the APK is served from Cloudflare R2 (`releases` bucket, public at
`https://releases.talken.in/android/Notes-Plus-<version>.apk`); from 16.6 every release is also a
GitHub Release (tag `vX.Y.0`) carrying the same APK, installer and ZIP (`docs/Push to production.md`).
The apps read `releases.talken.in/version.json` first and GitHub raw second: upload it to R2 too. The bucket
keeps only the current APK: upload the new one, push `version.json`, then delete the old object.
Notes+ on the web (the website repo's `web` branch, `app/`) is the notes app only, no vault or chat;
it reads and writes the same `users/{uid}/notes` shape and the same `NoteLock` envelope, so any
change to a note's format must be made there too. The desktop app (`pom.xml`) carries the same
version name, so the two stay in step. Linux builds of the desktop app come from WSL (`release/package-linux.sh`), published under R2 `linux/` and
announced by `version.json`'s `"linux"` entry, which the desktop app reads on Linux instead of `"desktop"`.
Bump `version.json` only when the APK for a new version is actually published, or every user
is prompted to download a release that does not exist.

## Landmines

- `lockValue` is stored and compared **in plaintext** in the `vaults` table — never assume
  it is hashed. (It is no longer the payload key, and no longer uploaded in the clear.)
- Changing a lock is **gated** while `VaultCrypto.hasUnmigratedLegacyPayloads()` holds,
  because pre-7.50 payloads were encrypted with the lock value itself.
  `BackupMigrationActivity` offers the three ways out.
- Nothing in the cloud path may delete an object a retained restore point still names. A
  fresh install has no baseline, which is what makes `Plan.needsChoice` true and sends the
  user to `SyncChoiceActivity` instead of mirroring.
- Room DAO `LiveData` getters return a **new** `LiveData` on every call, so
  `removeObservers(this)` on a fresh one detaches nothing. The gallery grid no longer uses
  LiveData for this reason; the albums observer is guarded by a one-shot flag. Hold the
  `LiveData` in a field if you ever need to detach one.
- Never use single-shot `Cipher.doFinal` on media. Android's AES-GCM buffers the whole input,
  so a 64 MB file already runs a 256 MB heap out of memory. Use `VaultCrypto` streams;
  `VaultCryptoTest` pushes 256 MB through a 128 MB test heap to keep this honest.
- `SecurityHelper.getEncryptedPrefs` throws rather than falling back. A plain-prefs fallback
  once made the app mint a new data key and store it in the clear.
- `allowBackup` is off and `data_extraction_rules.xml` excludes everything: Keystore-bound vault
  files are useless on another device, and the database holds lock values.
- `CloudSync` holds a process-wide lock for every mutating call. A restore started while a long
  backup runs waits ("Waiting for the backup in progress"); that is intended.
- If the release key ever changes, updates
  fail and users must uninstall, which deletes the Keystore key and with it every local vault
  file. Keep one release keystore, backed up, forever.
- Google sign-in needs the signing key's SHA-1 registered in the Firebase project
  (`notes-plus-88985`), and `app/google-services.json` re-downloaded after adding it. A new
  release key means adding its SHA-1 too, or sign-in fails for that build only.
- Gradle needs a full JDK: `JAVA_HOME="D:\Program Files\Java\JDK\jdk-21.0.8+9" ./gradlew ...`
  The IDE-bundled JRE has no `jlink` and the build fails on `androidJdkImage`.
- Two `file_paths.xml` exist; only `app/src/main/res/xml/file_paths.xml` is real.
- `app/src/main/xml/`, `drive_report.txt`, and `app/release/Notes+.apk` are stale artifacts.

## UI

Material 3 `DayNight` with an iOS-flavoured palette. Colours live in `values/colors.xml`
with a `values-night` counterpart — **use the semantic names** (`@color/app_background`,
`@color/text_primary`, `@color/text_secondary`, `@color/divider`, `@color/brand_yellow`),
never a raw hex, or the screen breaks in dark mode. There is no `values-night/themes.xml`
on purpose: it used to redefine the base theme without the button style.

Known and still open: white on `@color/brand_yellow` is ~1.5:1 and fails contrast —
`@color/on_brand_yellow` is the single value to change. Strings are still hardcoded in
layouts (`strings.xml` has only `app_name`), edge to edge (forced by targetSdk 36 on Android 15+) is
handled once for every screen in `NotesApplication.EdgeToEdge` (content padded by the system bars and the keyboard; the
media viewer pads itself, chat handles its keyboard), and almost nothing has a `contentDescription`.
