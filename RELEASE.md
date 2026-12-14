LSPosed module that deletes your own WhatsApp messages for everyone after the blue tick.

**v2.3: survives WhatsApp updates.** It finds WhatsApp's delete code by what the code does, so a new WhatsApp version no longer needs a new module. Built against 2.26.48.78, where v2.2 had stopped working.

- End a message with `#d` (default wait), `#d30` (30 seconds), `#d5m` (5 minutes) or `#d1h` (1 hour).
- Deletes survive a WhatsApp restart.
- Smaller APK for 64-bit ARM phones.
- If a future update changes things too much, the log says `OFF:` and which piece is missing. Logs: `grep WADelete /data/adb/lspd/log/modules_*.log`.

Install: install the APK over the old one, enable it in LSPosed for WhatsApp only, force-stop and open WhatsApp, then open **WA Delete**.

Not yet confirmed on a device. Modifying WhatsApp can get a number banned.
