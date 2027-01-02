# Notes

Notes and checklists that sync, encrypted, between an Android app and a browser extension.

**Use it yourself**, without changing any code:

- **On one device:** install the [extension](#install-the-extension) or the [app](#install-the-android-app). No account, no server.
- **Synced:** start [your own server](#your-own-server) with a button, free at Cloudflare. Or get a pairing code from someone who has one.

![The same notes in the small window of the browser and in the Android app](docs/pictures/sync.png)

![Three phones: a checklist, a text note with Markdown, and two widgets on the home screen, one like glass and one fully transparent](docs/pictures/phone.png)

| Folder | What |
|---|---|
| `extension/` | The extension for Brave and Chrome (small window, tab or sidebar), plain JavaScript without a build step |
| `extension/shared/` | Encryption, merging and the sync engine, used by the extension and the tests |
| `android/` | The Android app, in Compose. Built on GitHub (Actions → Android), never needs a local build |
| `worker/` | The Cloudflare Worker. A Durable Object keeps the encrypted records in its own SQLite database |
| `wrangler.jsonc` | The settings for the button that starts a server. `worker/wrangler.jsonc` is for a domain of your own |
| `docs/FORMAT.md` | The sync format, also for the Android app |
| `test/` | `npm test`. `shared/vectors.json` holds fixed values the Android app must reproduce |
| `.github/workflows/update-server.yml` | Brings a copy that the button made up to date. Does nothing here |
| `tools/serve.mjs` | Shows the extension's page at a local address, for trying changes |
| `tools/readme-pictures.mjs` | Makes the pictures here from the real app and extension, with made-up notes |
| `tools/runtime-check.mjs` | Syncs two devices through the Worker in Cloudflare's runtime, on this PC only |

## Install the extension

For Brave, Chrome and other browsers built on Chromium 125 or later.

1. Download `Notes-extension_<version>.zip` from the [newest release](https://github.com/t0ma5/Notes/releases/latest)
   and unpack it into a folder that stays where it is.
2. `brave://extensions` or `chrome://extensions` → Developer mode → Load unpacked → that folder.

To update, replace the files in the same folder and press reload there. Don't remove the extension: notes stay in the
browser until sync is set up, so that deletes them. Save a backup first. With the code from this repository, load the
`extension` folder instead.

## Install the Android app

Download `Notes_<version>.apk` from the [newest release](https://github.com/t0ma5/Notes/releases/latest) and open it on
the phone. It needs Android 8 or later, and works without Google Play services. A newer version installs over the old one
and keeps the notes. Every build in between is under Actions → Android (needs a login).

## Publish a release

1. Write what is new into `docs/RELEASE.md`. `VERSION` and `EXTENSION` are filled in by GitHub. Raise the version in
   `extension/manifest.json` if the extension has changed.
2. `gh workflow run android.yml --ref main -f release=true`, or Actions → Android → Run workflow, with the box ticked.

GitHub runs all tests, builds and signs the app, packs the extension and publishes both. If a test fails or the text is
missing, nothing is published. From another branch it only makes a draft.

## How the server works

```
Android app ─┐                               ┌─ one object per person (their encrypted notes)
             ├─ HTTPS ─ Cloudflare Worker ───┼─ one object per shared note
Extension  ──┘                               └─ one object with the list of people
```

- **Worker** (`worker/src/handler.js`): checks every request before anything is read or stored. Strangers are refused.
- **Storage** (`worker/src/store.js`): Durable Objects, each with a SQLite database of its own. No D1, KV or R2. A record
  is a number, an id and encrypted data, and images are encrypted files next to them; the server can't read the notes, because the key is only in the pairing code.
- **Syncing**: a device sends its changes and gets what is new since its last visit, all in one request. Merging
  happens on the devices, so they work without the server too. To save requests an open app doesn't ask for news again and again. It syncs:
  - when the app or a window of the extension is opened
  - 10 seconds after the last change, so several edits go out together. The Android app sends them at once when it is left.
  - when you come back to it and the last sync was over a minute ago, or had failed
  - when you press the sync button, left of the `+`
  - after 1, 5 and then every 15 minutes, as long as something could not be sent. Android may stop the app before that;
    then it goes out when the app is opened.
  - every 30 minutes with a widget on the home screen, about 48 requests a day
- **Cost**: fits the free plan. A sync is one Worker request plus one for each object it needs. An image is one request to
  send, and one for each device that gets it. The free plan stores 5 GB, thousands of images.
- **Firewall**: a rule on the domain should block everything that can't be a sync or an image, so scanners don't use up Worker requests:

  ```
  (http.host eq "<address>" and not (starts_with(http.request.uri.path, "/v1/") and (
    (http.request.method eq "POST" and len(http.request.uri.path) eq 41 and ends_with(http.request.uri.path, "/sync")) or
    (http.request.method in {"GET" "PUT"} and len(http.request.uri.path) eq 63 and http.request.uri.path contains "/image/"))))
  ```

  → Block. The vaults can't be listed there: every person and every shared note has one.

The exact format is in `docs/FORMAT.md`.

## Your own server

Without a server the notes stay on the device they were written on, and everything else works. To sync you need one of these:

- **A pairing code from someone who has a server.** They add you in Settings → People. Then nothing below is needed.
- **A server of your own**, with the steps below. No code has to be changed, and it needs no terminal and no domain.

You need free accounts at [Cloudflare](https://dash.cloudflare.com/sign-up) and GitHub. It is easiest to start in the browser
extension, because the phone can scan the code from there. The app has the same window.

![The window My own server in the browser extension and in the Android app: a line to copy, the guide, and a field for the address](docs/pictures/server.png)

1. Menu → Settings → Sync → **My own server** → Copy line. The key for your notes is made on your device and stays there. The
   line only tells the server who its admin is; nobody can read notes with it.
2. Press this button, sign in, and paste the line where it asks for `ADMINS`:

   [![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/t0ma5/Notes)

   It makes a copy of this repository in your GitHub account and starts the server from it. If it doesn't ask for `ADMINS`, add it afterwards: in
   Cloudflare open the Worker → Settings → Variables and Secrets → Add → type Secret, name `ADMINS`.
3. Cloudflare shows the address of the Worker, such as `notes-server.name.workers.dev`. Type it into the window and press
   Connect. If something is missing, the window says what.
4. Save the pairing code it shows then. Your other devices join with it: Add phone in the extension, or Code in the app. Both
   show it as a QR code, which another phone scans, and can copy it for the browser.

Whoever has the pairing code can read the notes, and without it a new device can't join. Nobody can recover it for you.

**What to know about a free address.** Anyone can send requests to a `workers.dev` address, and the firewall rule from
[How the server works](#how-the-server-works) can't protect it. Strangers get nothing, but each request counts for the
100,000 a day of the free plan. When they are used up, syncing stops until the next day (midnight UTC), and so do your other Workers in that
account. The top bar then says Daily limit instead of Offline. The notes stay on your devices. A domain of your own avoids that, see below.

### Update your server

The app and the extension are updated [from the releases](https://github.com/t0ma5/Notes/releases/latest), which has nothing to do with Cloudflare.
The server doesn't update by itself, and seldom has to: the release notes say when it has changed. The button made a copy of this
repository in your GitHub account, called `notes-server` or the name you gave it. There:

**Once:** Cloudflare leaves the actions out of the copy, so add this one. In your copy: Add file → Create new file. Type the name
`.github/workflows/update-server.yml`, paste [this text](https://raw.githubusercontent.com/t0ma5/Notes/main/.github/workflows/update-server.yml), and press Commit changes.

**For each update:** Actions → **Update server** → Run workflow. It puts the newest server into your copy, and Cloudflare deploys it.

Without the action: replace the folders `worker` and `extension/shared` in your copy with those from here (delete them, then Add file →
Upload files), and commit to `main`. Leave the `wrangler.jsonc` in the main folder as it is: it has the name of your Worker.

The notes on the server and `ADMINS` stay. Don't press the button again to update: that can start a second, empty server with another address.

### With your own domain, from the command line

This needs Node, and a domain that is already at Cloudflare.

1. `npm ci`, then `node tools/new-vault.mjs https://<address>`. It makes the pairing code of the admin, and the secret that tells the
   server who that is. Both are in `.tools/`, which is not in git.
2. In `worker/`: `npx wrangler deploy --domain <address without https://> --secrets-file ../.tools/secrets.json`.
   The address is not in `wrangler.jsonc`, because this repository is public. This server has no `workers.dev` address.
   Not in the main folder: from there it starts a second server, with a public `workers.dev` address.
3. In the extension: menu → Settings → Sync, paste the code. Then Add phone, and scan it with the app.

## Other people

Menu → Settings → People, only there for the admin: add someone by name and give them their code. They have notes of their own, and
can sync until they are removed. The apps can't make anyone an admin; the server only takes the code it was deployed with.
The admin made the codes, so the admin could read those notes.

To share one note, choose Share in its menu and give the other person that code. A pairing code is for your own
devices only.

## Runtime check

`tools/runtime-check.mjs` syncs two devices through the Worker in Cloudflare's runtime on this PC, and
`tools/extension-check.mjs` two browsers with the extension (`BROWSER` = path of Brave or Chrome).

On Windows ARM the runtime has no version of its own. In `.tools/workerd`, run
`npm pack @cloudflare/workerd-windows-64@<version of node_modules/workerd>` and unpack it there.

On GitHub, `tools/cross-check.mjs` syncs the Android code with the extension's code through the same Worker.

## Extras

- **Three kinds of notes:** texts with Markdown, checklists and counters. A list pasted into a checklist becomes one row for
  each line. Tasks in a text, written `- [ ] Milk`, can be ticked in View. Empty lines show there as you typed them.
- **Images:** paste a screenshot into a note in the browser (Ctrl+V), drop a file, or choose Add image in the menu. Without
  an open note it makes a new one. In Android: note menu → Add image or Paste image, or share it from another app. Large
  ones are made smaller first (2000 pixels, about 1.5 MB at most), so this is not a place for original photos. They show
  above the text, are encrypted like notes, and are kept on every device.
- **Backups** are encrypted with the pairing code: Import opens them on a device with the same code, and otherwise asks
  for it. Without that code nobody can open them. Before sync is set up there is no code, and backups are not encrypted.
- **Saving from the web:** in the browser, right-click a marked text, a link, an image or a page → Save to Notes.
  Everything from one page goes into one note, with its address and the tag `saved`, so the filter shows all of it. In
  Android, share text, a link or an image from any app to Notes and choose a note, or a new one. Nothing is read from
  a page before you choose Save there or press the keys for it. Marked text keeps its links, headings and lists. On the phone, marked text can also
  be saved from the menu that Android shows for it → Notes.
- **Tiles:** Settings → Look → Tiles shows the list in two columns, with the first lines of each note, or its image when it has no text.
  Pinned notes keep the whole width, and their rows can be ticked as before. In the small tiles a tap opens the note. They are
  moved like in the list: hold and drag, on the phone and with the mouse. The bin and what a search finds stay a list. Every device keeps its own choice.

  ![The list as tiles, in the small window of the browser and in the Android app: the pinned note over the whole width, the others in two columns](docs/pictures/tiles.png)

- **What the icon opens** (browser): Settings → Look → The icon opens. The small window is there at first, and closes with
  every click outside of it. A tab stays open, and the icon goes back to it instead of opening a second one. The sidebar stays
  next to the page, and another click on the icon closes it. Every browser keeps its own choice.
- **Sidebar** (browser): Alt+B opens it whatever the icon does, and so does the menu of the small window → Open in the sidebar.
- **Keys** (browser): Alt+N does the same as a click on the icon, Alt+B shows the notes in the sidebar, and Alt+S saves the marked text, or the
  whole page when nothing is marked. Settings → Keyboard shortcuts changes them. In the list, Alt+Up and Alt+Down move the note
  that has the focus, and in a checklist the row.
- **Search from the address bar** (browser): type `n`, a space, and words from a note. Up to 5 notes show up below; choose one
  to open it, or press Enter to see everything that was found. The whole title and Enter opens that note. What you typed doesn't get into the address of the page.
- **Several notes at once:** menu → Select notes, or a click with Ctrl in the browser. Then pin them, add tags, archive or delete them.
- **Archive:** note menu → Archive, for notes you are done with but want to keep. They leave the list, and the search still
  finds them. Menu → Archive shows them all, and Unarchive brings one back, as does restoring it from the bin. They sync like the others, and links and
  reminders go on. In a shared note it is up to each person.
- **Done rows come back:** type the beginning of a row that is ticked already, such as `mi` for `Milk`, and press Bring back
  below the field. Enter still adds what you typed.
- **Done rows go at once:** menu of a checklist → Delete done rows. Undo at the bottom brings them all back, for 5 seconds.
- **Rows to another list:** menu of a checklist or counter → Move rows.
- **Search:** finds notes that have all the words, in any order and place. Capitals and accents make no difference, so
  `aakkoset` finds `Ääkköset`. The places are marked in the list. A note
  that was opened from there leads back to what was found, and to the tag that was chosen.
- **From a text to a checklist and back:** note menu → Make it a checklist, or Make it a note. Each line becomes a row, and
  each row a task. Pin, tags, images, reminder and sharing stay.
- **Tags:** write `#work` anywhere in a note, or use the field for tags under it. The filter above the list shows them.
  Tags in quotes and code don't count.
- **Another name for a tag:** choose it above the list, then menu → Edit tag. The new name goes into every note that has it,
  also into the texts and the archive. The name of another tag puts both together, and Remove takes the tag away and keeps
  the word. Undo brings it back, for 5 seconds. Notes that are read only keep the old one, and so do the texts of shared
  notes: others read them too. A name with spaces can't be written as `#word`, so it goes into the field for tags.
- **Shortcuts** (Android): long press on the app icon → New note, New checklist or Search.
- **Button in the quick settings** (Android): a new note from any app, next to Wi-Fi and the flashlight. Settings → Button for a
  new note adds it on Android 13 or later. Before that, edit the quick settings and drag New note into them.
- **Pairing code in the password manager** (Android): offered after connecting, and later in Settings → Sync → Code → Save code
  (Android 14 or later). Whoever loses all devices needs this code: nobody can open the notes or backups without it.
- **Reminders:** note menu → Remind me. A due one stays on top of the list until it is done. They only show while the
  notes are open; there are no system notifications.
- **How many are due** (browser): a number on the icon in the toolbar, also while the notes are closed. It asks the server for
  nothing, so what was set or done on the phone changes it with the next sync.
- **Reminders that repeat:** every day, week, month or year. After Done it comes back at the next time, and a checklist is
  unchecked then.
- **Links between notes:** type `[[` in a text note and choose one, or note menu → Link to a note. It is written `[[Title]]` and
  can be tapped in View. When the other note gets a new title, links to it follow, except those in shared notes. Under a note,
  Linked from shows the notes that have a link to it.
- **App lock** (Android, in Settings): asks for the fingerprint, face or PIN of the phone, at the start and after a minute in the
  background. Widgets still show their note.
- **Screen stays on** (Android): Settings → Keep the screen on, for as long as a checklist is open. Off at first, because it
  uses more battery.
- **Older versions:** note menu → Older versions. One is kept when a note is changed again after 10 minutes, or when a
  lot is deleted at once; up to 20 for each note. Every device keeps its own, they are not synced.
- **Export as Markdown:** a zip with one file for each note, and the images, to be read without this app. It is not
  encrypted.
- **Import** takes backups, and Markdown: single `.md` files, or a zip such as that of the export or of an Obsidian vault. In
  the browser they can also be dropped on the window. The first heading or the name of the file becomes the title, a file
  with nothing but tasks a checklist. Of the fields at the start of a file, `tags` and `title` are kept. Images are
  only found in a zip. A note that is here already is not added again.
- **Updates:** Settings → Check for updates asks GitHub for the newest release, only when it is pressed. Nothing is
  installed by itself.
- **Weekly backup:** a file in the folder for downloads, under `Notes`. It can be turned off in Settings. It runs
  when the notes are opened, and needs Android 10 or later on the phone. The last 8 are kept
  and older ones deleted, as far as the app or the browser still knows that it saved them: not after installing again, or
  after clearing the list of downloads. That is only for files called `notes-weekly-<date>` (in the browser with four
  more letters, which tell browsers apart): backups you save yourself stay, and
  so do those from version 0.1.67 and before.

## Android widget

Long press on the home screen → Widgets → Note. It shows a note or a list, and scrolls when it is longer. In a
list the square ticks a row; a tap on the text or the title opens the note. The `+` of a checklist or counter opens a small
field over the home screen: every Enter adds a row, and what is still typed is added when it closes. Done rows can be brought
back there too. It works without the app lock, like the squares. Long press → Reconfigure changes how it looks, and Save keeps the note; or choose another one there.
The background is clear, which is fully transparent and what it starts with, glass or dark. The text is small, normal or large. Show title
hides the title of the note there; it stays when there is nothing else to show. The widget syncs every 30 minutes, and after every tick.

## Licence

Copyright (C) 2026 t0ma5. Notes is free software under the [GNU Affero General Public License, version 3](LICENSE): you
may use, change and share it. What you publish of it has to stay under the same licence, with its source code, and whoever
runs a changed server for others has to offer them its code too. It comes without any warranty.

Parts by others keep their own licences: the font Montserrat (SIL Open Font License 1.1, `extension/fonts/OFL.txt`) and the
QR code generator by Kazuhiko Arase (MIT, `extension/vendor/qrcode.js`).
