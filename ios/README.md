# Vault Stickies for iPhone and iPad

The same app as on Android, written in SwiftUI: a board of sticky notes stored as
Markdown files, synced by the same Rust engine (WebDAV, S3, your computer, or
the computer at home and a server when away). Notes live in
**Files › On My iPhone › Vault Stickies › Sticky**.

## Install without a developer account

You don't need a paid Apple Developer account. You sign the app yourself with a
free Apple ID. Apple then lets it run for **7 days** before it has to be signed
again, with at most 3 such apps on a phone at once. Your notes stay when you
re-sign.

1. **Get the app.** Download `VaultStickies-<version>.ipa` from
   [Releases](https://github.com/apoorvnema/vault-stickies-mobile/releases/latest).
   It is added separately, so the newest release may not have it yet. For another
   build: on the
   [iPhone app workflow runs](https://github.com/apoorvnema/vault-stickies-mobile/actions/workflows/ios.yml),
   open the newest green run, then download `Vault-Stickies-iOS` and unzip it.
2. **Install Sideloadly** on your Windows PC or Mac from
   [sideloadly.io](https://sideloadly.io). On Windows, also install iTunes and iCloud
   **from Apple's website** (not the Microsoft Store versions).
3. Connect the iPhone by USB, unlock it and tap **Trust**.
4. In Sideloadly, drop in the `.ipa`, enter your Apple ID and click **Start**.
   It may ask for your Apple ID password and a two-factor code. If it says the
   bundle ID isn't available, open **Advanced options** and tick
   **Change bundle ID**.
5. On the iPhone (iOS 16 or later), go to **Settings › Privacy & Security ›
   Developer Mode**, turn it on and restart.
6. Go to **Settings › General › VPN & Device Management**, tap your Apple ID
   and tap **Trust**.
7. Open **Stickies**. If iOS asks to find devices on your local network, tap
   **Allow**. The app needs this to sync with your computer.

**Every 7 days:** connect the phone and click **Start** again in Sideloadly. You
can also use [AltStore](https://altstore.io) instead of Sideloadly. Its
AltServer (on Windows or Mac) re-signs the app over Wi-Fi by itself while it is
running on the same network.

With a paid developer account ($99/year), a build lasts a year. To ship to
others, use TestFlight.

## Sync

## Where the notes live

On first launch, choose **Use app storage** (Files › On My iPhone › Stickies) or
**Pick a folder**, for example your Obsidian vault in Files › On My iPhone ›
Obsidian or in iCloud Drive. Picking the vault itself uses its `Sticky`
folder. Change it later in **⋯ › Pick a folder** or Settings. With the Vault
Stickies Bridge plugin in that vault, the board shows Obsidian's last sync,
and tapping it (or pulling down) asks Obsidian to sync. When the app also
syncs by itself, it takes turns with Obsidian, as on Android.

## Photos and drawings

Tap **＋** in a note, or the buttons in the **Take a note…** bar, to take a
photo, add images or draw. Tap a drawing to change it. They work as on Android,
and the files are in the `attachments` folder of your notes.

## Sync

Open **⋯ › Settings › Sync**. The settings are the same as on Android:

- **WebDAV** or **S3**: the same server and folder as Obsidian's Remotely Save
  or Remotely Sync. Paste the plugin's settings link to fill the form.
- **My computer**: on the computer, open Vault Stickies › Settings › Phones and
  click **Pair a phone**. Then scan the QR code with the iPhone's **Camera** and
  tap the link. Or copy the link and paste it in the app.
- A server plus **Use my computer when nearby**: syncs instantly with the
  computer on the same Wi-Fi, and with the server when you're away.

While the app is open, an edit syncs 2 seconds later. Changes from the computer
arrive at once, and changes from a server within 30 seconds. iOS also lets the
app sync now and then in the background, but iOS decides when.

## Projects and the daily journal

As on Android: the row above the cards has your projects, which are folders in
the notes folder. Tap a project to see only its notes, and tap it again to
rename or delete it or to add a journal. **Move to a project** is under a long
press on a card. A journal is one card with a page for each day: swipe, use the
arrows, or tap the day for a calendar. Pages are notes such as
`Work/Journal/2026-12-29.md`, made once you write something. There are no
projects when the notes folder is itself a whole Obsidian vault.

## Reminders

Set one on a whole note (the bell at the top of the editor, or **Remind me…**
when you long-press a card) or on a checklist item (the bell above the
keyboard). They are kept in the notes, as in the other apps. iOS alerts at the
time by itself, also offline; **Done**, **Snooze** and **Stop** are under a long
press on the alert, and swiping it away stops it. An alert answered on another
device goes away here at the next sync, which can take a while when the app
isn't open. iOS plans the next 60 reminders; opening the app plans more.

## Build it yourself (Mac)

```sh
brew install xcodegen
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
./ios/build-rust.sh          # Rust engine → ios/Generated (XCFramework + Swift bindings)
cd ios && xcodegen generate  # → VaultStickies.xcodeproj
open VaultStickies.xcodeproj
```

In Xcode, pick your team under **Signing & Capabilities** (a free Apple ID
works), plug in the phone and press Run.

The **iPhone app** workflow (`.github/workflows/ios.yml`) builds on GitHub's
macOS runners: it runs the unit tests on a simulator and makes the unsigned
`.ipa`. It only runs when started by hand (Actions › **iPhone app** › **Run
workflow**), so pull requests are not built for iPhone. Give it a version to add
the `.ipa` to that release, or leave it empty to only test and build a branch.

## Code map

- `VaultStickies/NoteFormat.swift`: parse and compose notes, frontmatter (a port of `NoteFormat.kt`)
- `VaultStickies/Remind.swift`, `Reminders.swift`: reminders in the notes (a port of `Remind.kt`), their notifications and the sheet to set them
- `VaultStickies/NoteStore.swift`: where notes live (app storage, or a folder picked in Files; a vault uses its `Sticky` folder), notes and trash, board order, undo
- `VaultStickies/ObsidianBridge.swift`: the bridge plugin's sync report, the link that asks Obsidian to sync, and taking turns with it (a port of `SyncStatus.kt` and `ObsidianTurns.kt`)
- `VaultStickies/Markdown.swift`: Markdown on cards and in the preview, link cards (a port of `Markdown.kt`)
- `VaultStickies/MarkdownEditor.swift`: the editor's text view: live styling, list continuation, checkboxes, formatting bar (the rules of `EditorState.kt`)
- `VaultStickies/App.swift`: setup screen, `vaultstickies://` links (`pair`, `board`, `new`, `open?note=`), one alert for links
- `VaultStickies/SyncService.swift`: when and how to sync (a port of `CloudSync.kt`), finding the computer with Bonjour
- `VaultStickies/FileFolder.swift`: the notes folder as the Rust engine sees it
- `VaultStickies/*View.swift`: the screens
- `../rust/`: the UniFFI wrapper around the sync engine, shared with Android
