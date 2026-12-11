# WA Delete

LSPosed module that deletes your own WhatsApp messages **for everyone** once they get the blue tick. It calls WhatsApp's own delete code from inside WhatsApp, so it needs root and does not click anything on screen.

## How it works

End a text message with a trigger and send it. When the recipient reads it, the module waits, then runs the same two steps as a manual **Delete for everyone**.

| Message ends with | Deleted after the blue tick |
|---|---|
| `#d` | default wait (10 seconds) |
| `#d30` | 30 seconds |
| `#d5m` | 5 minutes |
| `#d1h` | 1 hour |

- The maximum wait is 24 hours.
- Pending deletes are saved and resume when WhatsApp starts again. Anything overdue by more than 48 hours is dropped.
- Failed deletes are retried three times, then you get a notice to delete by hand.
- The **WA Delete** app sets the trigger, the default wait and notices, shows pending and deleted counts, and can cancel everything pending.

## Requirements

- A rooted Android phone with LSPosed or Vector
- WhatsApp **2.26.47.82**, `com.whatsapp` (not Business). On any other version the module switches itself off and logs `OFF`. Turn off WhatsApp auto-updates.

## Install

1. Download the APK from the latest successful run under **Actions** on this repository (artifact `wa-autodelete`).
2. Install it, open LSPosed, enable **WA Delete Hook** and tick **WhatsApp** only.
3. Force-stop WhatsApp and open it.
4. Open **WA Delete**. It should show **Connected**. Press **Save**.
5. Test in a chat where a mistake doesn't matter: send `test #d`.

## Limits

- Text messages in one-to-one chats only. No media, no groups.
- Read receipts must be on for both people. Without a blue tick nothing happens.
- A delete waits only while WhatsApp is running. If it is closed, the delete runs after the next start.
- The other person still sees "This message was deleted". They may already have read it, copied it or had a notification.
- Messages older than WhatsApp's own delete-for-everyone window cannot be deleted.
- Modifying WhatsApp is against its terms. Your number can be banned.

## Status

Version 1.1 was confirmed working on 2.26.47.82. Versions 2.0 (restart recovery, new settings app) and 2.1 (design polish) build successfully but have not been confirmed on a device yet.

## Build

GitHub Actions builds a debug APK on every push (`.github/workflows/build.yml`), using Java 17 and Gradle 8.9. The workflow caches one debug signing key so later builds install over earlier ones.

Locally: `gradle :app:assembleDebug`

## Logs

All lines are tagged `WADelete`. Read them with:

```
su -c 'grep -h WADelete /data/adb/lspd/log/modules_*.log'
```

Useful lines: `READY`, `BLUE TICK`, `DELETE QUEUED`, `FAILED`, `OFF`. `DELETE QUEUED` means the request was handed to WhatsApp, not that the other phone received it.

## Layout

- `app/src/main/java/com/nicolous/wadelete/Hook.java`: the hook. Finds the receipt handler by a string search, and uses WhatsApp's obfuscated `X.*` classes for deleting, so it is tied to one version.
- `.../SettingsActivity.java`: the settings app. It talks to the hook by broadcast, protected by a signature permission.
- `.github/workflows/build.yml`: CI build.

## Porting to another WhatsApp version

The `X.*` names in `Hook.java` (`X.17U`, `X.FnX`, `X.13d`, `X.EFC`, and the field names on the message class) change between releases. Trace a manual delete-for-everyone to find the new ones. The receipt hook uses DexKit and may survive updates, but the delete path will not.

## Other branches

- `accessibility-clicker`: an earlier rootless version that drives WhatsApp's menus with an accessibility service. Untested.

## Credits

Settings screen design rules from [unslop](https://github.com/heydamir/unslop) by Damir Sokolovsky, CC BY 4.0. Method lookup by [DexKit](https://github.com/LuckyPray/DexKit).
