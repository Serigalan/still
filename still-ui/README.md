# still-ui

Stateless Jetpack Compose UI library for Sotto, made with the
[Kompakt Kit](https://github.com/Serigalan/kompakt-kit) (the submodule `kompakt-kit`), which
builds on Mudita's [MMD](https://github.com/mudita/MMD). This module has **no dependency on
`signal-bridge` or Rust**; every screen takes plain UI data classes and callbacks.

## Files

| File | Screens & components |
|---|---|
| [`Common.kt`](src/main/java/com/kongeskog/still/ui/Common.kt) | How Sotto puts the kit's parts together: `Screen` (the kit's header over the content), `Paragraph`, `Problem`, `InlineButton`, `EntryList` for long lists, and `rememberAsk`, the question before something that cannot be taken back. |
| [`ChatPages.kt`](src/main/java/com/kongeskog/still/ui/ChatPages.kt) | Page turns for a conversation and a PDF, whose content the kit's pages cannot hold. |
| [`ChatScreens.kt`](src/main/java/com/kongeskog/still/ui/ChatScreens.kt) | `ConversationListScreen`, `ConversationScreen` (composer, voice recording bar, bubbles, reactions, quotes, polls), `AttachScreen`, `NewPollScreen`, `PhotoScreen`, `MessageScreen`, `CallScreen`, and `AttachmentMedia` in-memory `.stla` bitmap decoding. |
| [`MessageParts.kt`](src/main/java/com/kongeskog/still/ui/MessageParts.kt) | What a bubble can hold: styled text, link previews, contact cards, view-once photos; `ReactionsScreen` and `MessageInfoScreen`. |
| [`MoreScreens.kt`](src/main/java/com/kongeskog/still/ui/MoreScreens.kt) | `ContactsScreen`, `NewGroupScreen`, `DetailsScreen`, `MemberScreen`, `TimerScreen`, `RenameScreen`, `SafetyNumberScreen`, `SearchScreen`, `SettingsScreen`, `ConfirmScreen`, and the call link screens. |
| [`GroupScreens.kt`](src/main/java/com/kongeskog/still/ui/GroupScreens.kt), [`ProfileScreens.kt`](src/main/java/com/kongeskog/still/ui/ProfileScreens.kt), [`BackupScreens.kt`](src/main/java/com/kongeskog/still/ui/BackupScreens.kt), [`TaskScreens.kt`](src/main/java/com/kongeskog/still/ui/TaskScreens.kt) | Group administration, the profile, backups, and the task chats. |
| [`Find.kt`](src/main/java/com/kongeskog/still/ui/Find.kt), [`Forward.kt`](src/main/java/com/kongeskog/still/ui/Forward.kt), [`Location.kt`](src/main/java/com/kongeskog/still/ui/Location.kt), [`PdfScreen.kt`](src/main/java/com/kongeskog/still/ui/PdfScreen.kt), [`WebScreen.kt`](src/main/java/com/kongeskog/still/ui/WebScreen.kt) | Finding someone, forwarding, sending a place, and showing PDFs and web pages. |
| [`LinkScreens.kt`](src/main/java/com/kongeskog/still/ui/LinkScreens.kt) | `WelcomeScreen` and `LinkScreen` (QR code rendering for secondary device linking). |
| [`ScanScreen.kt`](src/main/java/com/kongeskog/still/ui/ScanScreen.kt) & [`Scanner.kt`](src/main/java/com/kongeskog/still/ui/Scanner.kt) | Monochrome CameraX + ZXing QR scanner for linking Signal Desktop from the main device. |
| [`SpikeScreen.kt`](src/main/java/com/kongeskog/still/ui/SpikeScreen.kt) | Library self-check diagnostic list (`SpikeScreen`). |

## Design rules

- **The kit first:** header, rows, buttons, fields, switches, choices, sheets, type (`KitType`)
  and icons (`Glyphs`) come from the kit. What is missing there and useful to other apps is
  added there; only what belongs to a messenger alone (bubbles, the composer, call buttons) is
  drawn here, in the kit's colours and type.
- **Black on white:** `Ink` on `Paper`. Grey means that something cannot be used now, or is the
  hint of an empty field. Message direction is shown by border weight (2 dp outgoing vs 1 dp
  incoming) and corner shape rather than tinted fills.
- **Pages, not scrolling:** `PagedList` for mixed rows and forms, `PagedRows` or `EntryList` for
  long lists. Swipes, the volume keys and the bar at the side turn them.
- **No animations, no pop-up menus:** what can be done with something is a page of its own. Only
  the question before something final (`rememberAsk`) and the message bar lie over a screen.

## In-memory photo decoding

`AttachmentMedia.readBytes` is an optional hook wired by `MainActivity` to
`SignalClient.readAttachmentBytes`. When decoding `.stla` attachments, `decode()` fetches
decrypted bytes off the main thread, subsamples directly via `BitmapFactory`, and zeroes
the `ByteArray` in a `finally` block without touching disk.

## Previewing layouts without an account

Use `DemoActivity` in the `app` debug build (`gradle assembleDebug -Pemulator`) to launch
any screen directly with sample data:

```sh
adb shell am start -n com.serigalan.still.debug/com.kongeskog.still.DemoActivity --es screen chat
```
