LSPosed module that deletes your own WhatsApp messages for everyone after the blue tick.

**v2.9: history screen, media file removal, groups (opt-in). v2.8: chats show when and what you last sent, so hidden-number chats are recognizable. v2.7: per-chat modes (Default, Always delete, Never) in the new Chats list. v2.6: builds the delete message itself when WhatsApp's helper cannot be found. v2.5: finds the delete builder through the objects that own it. v2.4: fixes the crash on blue tick seen in v2.3 (wrong message key field picked).** v2.3 introduced: survives WhatsApp updates. It finds WhatsApp's delete code by what the code does, so a new WhatsApp version no longer needs a new module. Built against 2.26.48.78, where v2.2 had stopped working.

- End a message with `#d` (default wait), `#d30` (30 seconds), `#d5m` (5 minutes) or `#d1h` (1 hour).
- Deletes survive a WhatsApp restart.
- Smaller APK for 64-bit ARM phones.
- If a future update changes things too much, the log says `OFF:` and which piece is missing. Logs: `grep WADelete /data/adb/lspd/log/modules_*.log`.

Install: install the APK over the old one, enable it in LSPosed for WhatsApp only, force-stop and open WhatsApp, then open **WA Delete**.

Not yet confirmed on a device. Modifying WhatsApp can get a number banned.
