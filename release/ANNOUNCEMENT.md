## Notes+ for Windows and Linux 23.3

Works with Notes+ 23.2 for Android and Notes+ on the web (notes.talken.in/app).

### New in 23.3
- **Drag selected text:** within a note or a file it moves; to another note or another program it's copied, and the original stays. Text from other programs can be dropped into Notes+ too. It works in notes, lists, titles, the Editor, search and chat.
- **Send photos and videos to a vault from your file manager.** On Windows, right-click one and choose **Notes+ vault**, or select several and choose **Send to → Notes+ vault** (on Windows 11, under Show more options). On Linux, it's in the right-click menu of Files and Nemo (under Scripts) and Dolphin. Enter the vault's lock and choose an album; Notes+ then offers to move the originals to the Recycle Bin.
- **To hide that menu entry:** the vault's Settings → Security → Show in the right-click menu.
- **Ctrl+W on the notes** closes the window. With several tabs it closes the tab, and a file in the Editor closes first.

### From 23.2: pictures in share links
- **Notes shared by link show their pictures** to anyone with the link, without an account. They're smaller copies, without the place they were taken. Links you already made get theirs after the next sync.
- **Stop sharing** takes the pictures down too, and so does deleting your account, which used to leave its links up.

### From 23.1: easier to read
- **Notes:** wrapped lines sit close together, and a new line has clear room above it, so you can tell them apart at a glance. Bullets, numbers and tick boxes are level with their words.
- **The Editor:** the same, at Notepad's text size and line height.
- **Line spacing** starts afresh at the new, tighter setting; change it from the formatting bar. The Kerning slider is gone: it never did anything.

### From 23.0
- **Two vaults, one lock:** if two photo vaults have the same lock (made on two devices, then synced), the lock screen now asks which one to open. It used to open the first and hide the other. The vault's settings show "Same lock as …".
- **Your phone's changes show at once:** a sync could say "nothing changed" just after another device backed up. Two devices backing up at the same time now join their changes.
- **A clearer count:** what your vaults hold, and separately what is only kept for older restore points.
- **Dates changed on your phone** (new in Android 23.0) show here after a sync.

### From 22.9: the photo vault's sync
- **Much faster:** on a test connection, a sync with nothing new went from 16 seconds to under one, one new photo from 17 seconds to about one, and a first backup of 40 photos from 46 seconds to 10.
- **Its status, in the vault's Settings → Sync:** the last backup, how much is backed up, what is still waiting, and live progress. If it stopped, why, with Reconnect or Try again.
- **Sync log:** what each sync did, how long it took and why it stopped. It never names your photos, locks or account.
- **Photos not backed up yet** have a small cloud on them.
- **Restore points** are a short list: the latest three, then "Older" by month.
- **Phone and computer together:** they no longer save the same backup again after each other, and both use the same folder if Google Drive holds two with one name.

### From 22.7: opens sooner, finishes syncing
- **Opens sooner:** the window appears about a quarter sooner than in 22.6, and your notes about a seventh sooner, measured side by side on Windows.
- **Keep Notes+ ready** (Settings → Startup, off unless you turn it on): Notes+ waits by the clock after you close it, and opens in about a tenth of a second.
- **Closing finishes syncing:** notes, hidden notes, pictures and photo vault changes still on their way go up first. A small popup says what's left, with an icon by the clock, and Notes+ then closes by itself.
- **The photo vault** backs up what changed when you leave it, if Google Drive is connected.
- **Fixed:** leaving the vault during its sync at unlock could take the key away before the sync ended.

### From 22.6: a better Editor
- **Every file has its own tab**, in the bar along the bottom. Opening a file no longer replaces the one you had.
- **Unsaved text is kept.** Close Notes+ and your files and unsaved words are back next time, without a question. Closing a single tab still asks.
- **A calmer page:** edge to edge, easier letters and spacing, a soft selection, and scrolling that glides.
- **Find marks every match**, and Replace all keeps your place and undoes in one step.
- **Long files** type as smoothly as short ones.
- **Saving keeps your place**, and asks first if something else changed the file meanwhile.
- **Ctrl+B, I and U** put Markdown marks only in `.md` files now.
- **Menus and dialogs:** the right-click menu in notes and files is readable in dark mode, with icons and shortcuts. Dialogs are tighter, with smaller corners.

### From 22.5
- **Opens faster:** about a fifth less waiting from click to window, measured on Windows. What Java used to prepare at every start now comes ready with the app, and it uses nothing while Notes+ is closed.
- **A smaller download**, though it takes more room once installed.

### From 22.4
- **Settings in a sidebar:** pick a category on the left, its settings show on the right. The Account screen is now called Settings.
- **Vaults that sync:** in the main vault's settings, under Sync, a switch for each vault. The main vault always syncs.
- **Do in background:** a vault sync, backup or restore can shrink to a label at the bottom right while you carry on. If you leave the vault, it closes at once and the job finishes by itself.
- **Pictures and recordings in notes** sync more reliably: they go up and come down while the note is open too, one file Drive refuses no longer stops the rest, and Notes+ tells you when Google Drive needs reconnecting.

### From 22.3
- **Notes linked to a file** have line numbers too, matching the file's own lines, and Ctrl+L to go to one.

### From 22.2
- **The Editor:** line numbers, and Ctrl+L to see how many lines there are and go to one.
- **Keep a vault only on this computer:** out of the Drive backup and sync, from the vault's settings.
- **Hidden notes' lock:** a lock you change on one device now always reaches the others.

### From 22.1
- **Ultimate notes:** the cross on a checklist's last item, or Backspace in it when it's empty, now removes that checklist. It used to put an empty item straight back.

### From 22.0
- **Tabs:** Ctrl+T, or Ctrl+click or middle-click a note. They sit along the very bottom, only while two or more are open. Drag one out for a window of its own, or onto another Notes+ window.
- **The bin:** deleted notes wait 30 days (or 2 weeks, 90 days, 6 months, or no bin) before they go for good.
- **Renew list** unticks everything on a list, with Undo.
- **Mind maps in Ultimate notes** take every key and option a mind map note has.
- **Hidden notes** stay hidden on every device, shared ones too.
- **Update Notes+ on every device**: older versions still show a note that's in the bin.

### From 21.0: Ultimate notes
- **A new kind of note** (New → Ultimate): words, checklists, mind maps, voice notes, days and pictures on one page, with no boxes around them.
- **Type `/`** on an empty line to put one in right there; the bar at the bottom does the same.
- **Anything inside anything:** the + beside a checklist item puts a mind map, checklist, voice note or picture under it; "Put inside this idea…" in a mind map gives an idea a page of its own (its badge opens it).
- **The handle** beside each element nests it, brings it out, moves it, adds below or removes it.
- **The formatting bar** now stays fixed and solid above the page instead of sliding over your words.
- **Update Notes+ on every device**: older versions open an Ultimate note as plain text.

### From 20.1
- **Lists:** each item's words now sit level with their tick box.

### From 20.0: resize and place pictures
- **Click a picture** in a note or journal to select it: drag the handles on its corners and sides to make it smaller or larger (a share of the page, in steps of 5%).
- **The bar on it**: S, M, L, Full and Auto (as it comes), left / centre / right, move up / down, view and remove. Right-click gives the same choices.
- **Drag the picture into your words** to move it there; it lands between paragraphs, never inside a sentence.
- Double-click views it; Delete removes the selected one; Esc lets go.
- The size and place are kept in the note (`![[IMG_….png|60%|center]]`), so a picture looks the same on Android, Windows, Linux and the web. **Update Notes+ on every device**: 19.9 and older show a resized picture as broken.

### Also from 19.9
Undo in text notes, the formatting bar that stays at the top, Sync now in a note's menu, and vault deletions that reach every device.

### Install
- **Windows**: download `Notes-Plus-Setup-23.3.exe` below and run it. Already have Notes+? The app offers the update automatically. If SmartScreen warns, choose **More info → Run anyway**.
- **Linux**: `sudo apt install ./notes-plus_23.3_amd64.deb`, or make the AppImage executable and run it.
