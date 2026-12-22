# Sotto

A Signal client for the Mudita Kompakt,
designed for its E Ink screen. It talks to the real Signal service, so you keep your number
and your contacts keep using Signal as before.

Sotto is **unofficial**. It is not made, endorsed or supported by Signal or by Mudita.

Sotto began as a fork of [Still](https://github.com/kongeskog/still) by kongeskog and is now
developed on its own. It is a separate app (`com.serigalan.still`, kept so that updates
install over earlier builds), signed with its own key: it installs next to Still, shares
nothing with it, and is linked to Signal as a separate device.

## Read this first

- Signal has no supported way for other apps to connect. Sotto builds directly on Signal's
  open-source Rust [libsignal](https://github.com/signalapp/libsignal) libraries and can stop
  working whenever Signal changes its service. Expect to update it every month or two.
- This is early software, used daily by one person. Parts of it have had little or no
  testing. Don't make it your only way to reach someone who matters until you have tried it
  alongside the official app.
- Installing means sideloading an APK over USB, from the [releases page](https://github.com/Serigalan/still/releases) or built yourself.

## Screenshots

Taken on an emulator with made-up conversations, in greyscale as the Kompakt shows them.

| | | |
|---|---|---|
| ![Conversation list](docs/screenshots/conversations.png) | ![Conversation](docs/screenshots/conversation.png) | ![Voice note and file](docs/screenshots/attachments.png) |
| ![Message actions](docs/screenshots/message-actions.png) | ![Group details](docs/screenshots/group-details.png) | ![New group](docs/screenshots/new-group.png) |
| ![Incoming call](docs/screenshots/incoming-call.png) | ![Call](docs/screenshots/call.png) | ![Safety number](docs/screenshots/safety-number.png) |
| ![Search](docs/screenshots/search.png) | ![Settings](docs/screenshots/settings.png) | |

## What it does

- One-to-one and group messages, with delivery and read ticks
- Replies, reactions, mentions in groups, editing and deleting sent messages
- Bold, italic, strikethrough, monospace and spoiler text; link previews, contact cards and
  view-once photos
- Disappearing messages, including changing the timer
- Photos, files and voice notes, both ways; voice notes at 1×, 1.5× or 2×, one after the other
- Forwarding messages and files to other conversations
- Sending your location as a map link, and opening places others send in a map app
- Drafts that are kept until sent, also across restarts
- Polls: create them in groups, vote, see who voted for what, end your own
- Voice calls, one to one and in groups, and call links (no video)
- Groups: create, rename, add and remove members, leave; descriptions, admins, "only admins
  can send", invitations, and group links with or without admin approval
- New conversations by phone number or username, also with people not in your contacts
- Message requests: someone unknown who writes first is accepted, blocked or deleted, and
  learns nothing until accepted; or block unknown people altogether
- Notifications for messages and calls, from one person and in groups, each with a switch, a
  sound, a vibration and a content of its own
- Typing indicators, read receipts
- Mute, pin, archive, mark unread, block, safety numbers, search; a long press on a
  conversation offers the most common of these
- The unread conversations on a page of their own: scroll up from the top of the list to open
  it, and on past its end to be back; or by a button (Settings > Chats > Unread messages)
- Your profile: name, About and username
- Message history transferred from the official app when you link
- Backups to a folder on the phone, by hand, daily or weekly, in the format of Signal's
  on-device backups; restore them with your recovery key, also when setting Sotto up
- Backups in Signal's cloud, encrypted, daily or weekly, while Sotto is your main device: the
  messages without photos and files, at the place and in the format of Signal's own free
  backups, so that Signal's apps can restore them with your recovery key
- Link and remove secondary devices (such as Signal Desktop) when Sotto is your main device
- Optional task chats (off by default, under Settings > Advanced): each chosen CalDAV list
  becomes a chat of its own, synced at times you choose. Open tasks are listed nearest due
  first, with their date above and a box to tick them off; due tasks are bold. A new task
  arrives like a new message, and in lists you allow it, new tasks can be written from the
  chat, on a page of its own, with a due day picked from a month and a time if wanted. Tasks
  ticked off in the last 30 days stay viewable from the chat's menu. Task chats can be pinned,
  archived and marked unread like any other, and you can be notified when a task falls due

It looks and behaves like Mudita's own Messages app: white screen, no animation, plain rows.

## What it does not do

- Video calls, stories, payments
- Older media in transferred history (a photo Signal no longer offers shows as the word "Photo")
- Change your profile photo
- Keep Signal's encrypted cloud copy of your contacts and settings up to date. Only pins,
  archived conversations, conversations marked unread, your name and your username are
  passed on to it
- Run on anything but the Kompakt. It may work on other Android 12+ phones, but nothing else
  has been tried.

## Building

You need Rust (with the `aarch64-linux-android` target, plus `x86_64-linux-android` for the
emulator), `boltffi`, JDK 17, the Android SDK (platform 35, build-tools 34, NDK 27.1), and
Gradle 8.10. The screens are made with the [Kompakt Kit](https://github.com/Serigalan/kompakt-kit),
a git submodule: clone with `--recurse-submodules`, or fetch it afterwards as below.

```
git submodule update --init
(cd rust/crates/still-ffi && boltffi pack android --release)
gradle assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

`local.properties` must point at your SDK (`sdk.dir=...`). Without a `release.keystore` the
build is signed with the debug key, which is fine for personal use. If you later switch
keys without an APK Signature Scheme v3 rotation lineage, Android will refuse to install
over the old build, and uninstalling deletes Sotto's copy of your account.

For signed release APKs (including optional v3 signing key rotation via `still.signing.lineage`
in `local.properties`), run `./tools/release-apk.sh`, which writes a verified
`dist/sotto-<version>.apk`.

`gradle assemblePreview` builds an R8-minified side-by-side `…still.rust` app, and
`gradle assembleDebug -Pemulator` builds a separate `…still.debug` app that includes
`DemoActivity`: every screen with made-up data, for working on layout without an account.

## Setting up

Install the APK from the [releases page](https://github.com/Serigalan/still/releases) the way
you sideload any other app on the Kompakt. It is a separate app from Still, so it
starts empty: link it to Signal as a new device and bring your history across while linking.
Both apps can stay installed. If you stop using one, also remove it under Linked devices in
Signal.

Sotto starts as a **linked device**, next to the official Signal app, which keeps working.
You need an existing Signal account: Sotto cannot register a new phone number yet. If you
have none, create it in the official Signal app first.

1. Open Sotto and tap **Link to Signal**. A QR code appears.
2. In Signal: Settings > Linked devices > Link a new device.
3. Scan the code:
   - **Signal is on another phone:** point it at the Kompakt's screen.
   - **Signal is on the Kompakt itself:** it cannot scan its own screen. Photograph the code
     with another phone or camera, then scan that photo from the other screen. A code lasts
     90 seconds; tap **New code** just before you take the photo to get the full time.
4. Choose **Transfer message history** if you want your old conversations.

Sotto restarts, connects, and fills in your conversations. Recent photos and files
come along if your main device offers them; older ones show as a placeholder.

If you have a computer with adb to hand, `tools/show-link-code.sh` reads the code from the
phone and shows it in your browser instead. It needs Java and this project built once.

Use Sotto this way for a while. When you are ready to drop the official app:
Settings > Account > **Make this the main device**. This signs the official app out. No SMS
code is needed and your safety numbers do not change. The way back is to register the
official app again with your number.

## Keeping it working

Signal's servers stop accepting a client version about three months after its release.
Sotto shows **Update due** 60 days after its libraries were last brought up to date.

To update: raise the `libsignal` tag in `rust/Cargo.toml` (and `ringrtc-android` in
`signal-bridge/build.gradle.kts` when needed), update `USER_AGENT` and `LIBRARIES_UPDATED` in
`rust/crates/still-signal/src/env.rs`, rebuild the native libraries with
`boltffi pack android --release`, and rebuild and install the APK (or run
`./tools/release-apk.sh`).

## How it is put together

- [`rust/`](rust/README.md): the Signal core ([`still-sqlite3mc`](rust/crates/still-sqlite3mc/README.md),
  [`still-store`](rust/crates/still-store/README.md),
  [`still-signal`](rust/crates/still-signal/README.md),
  [`still-core`](rust/crates/still-core/README.md),
  [`still-ffi`](rust/crates/still-ffi/README.md)), built on official `libsignal` Rust crates
  and bridged to Kotlin via BoltFFI.
- [`signal-bridge/`](signal-bridge/README.md): thin Android shell over the Rust core
  (foreground service, Android Keystore key wrapping, wake locks, and RingRTC calls).
  `SignalClient` is the only class the rest of the app uses.
- [`still-ui/`](still-ui/README.md): the screens, in Jetpack Compose.
- [`kompakt-kit/`](https://github.com/Serigalan/kompakt-kit): the building blocks of the screens
  (header, rows, pages, buttons, fields, sheets, type and icons), a submodule shared with other
  apps for the Kompakt. It builds on Mudita's [MMD](https://github.com/mudita/MMD) components.
- [`app/`](app/README.md): the activity, navigation, and in-memory media viewing and playback.
- [`tools/`](tools/README.md): release APK signing (`release-apk.sh`) and the desktop QR linking helper.

Calls use Signal's [RingRTC](https://github.com/signalapp/ringrtc).

## Privacy

Sotto talks only to Signal's servers, and to a CalDAV server only if you turn on the task chats
and set one up. It has no analytics, no crash reporting and no accounts of its own. The task
chats' password and tasks are kept encrypted with a key wrapped by the Android Keystore, and
are never sent to Signal.

Messages, contacts and Signal keys are stored encrypted at rest in SQLite (`sqlite3mc` in
SQLCipher v4 mode: `AES-256-CBC` with `HMAC-SHA512`) under a 256-bit key wrapped by
hardware-backed Android Keystore (`AES-256-GCM`). Attachments are stored encrypted on disk
(`.stla`, chunked `AES-256-GCM-SIV`) and decrypted directly in memory for photos and voice
notes. Rust heap memory is zeroed on free via `zeroizing-alloc`.

## Licence

GPL-3.0; see `LICENSE`. Sotto builds on Signal's [libsignal](https://github.com/signalapp/libsignal)
and [RingRTC](https://github.com/signalapp/ringrtc) (AGPL-3.0), `sqlite3mc` (MIT), BoltFFI,
`zeroizing-alloc` (MIT/Apache-2.0) and the Kompakt Kit (Apache-2.0; see its
[NOTICE](https://github.com/Serigalan/kompakt-kit/blob/main/NOTICE)), with protocol flow
originally adapted from [signal-cli](https://github.com/AsamK/signal-cli) (GPL-3.0).

"Signal" is a trademark of Signal Technology Foundation. "Mudita" and "Kompakt" are
trademarks of Mudita.
