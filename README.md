# Claude Usage (Android: Quick Settings tile + notification)

A Quick Settings tile in the pull-down shade:

- **Title:** `5h 42% · 7d 18%`
- **Subtitle:** `Updated 10:32 AM`. After a failed refresh it keeps the last numbers
  and shows `10:32 AM · reason`.
- **Tap:** refresh now. Nothing runs in the background.
- **Long-press:** opens the app, which shows reset times and has sign-in/sign-out.

## Notification
Off / Smart / Always. Smart shows a silent notification only when 5h or weekly usage is at or
above a threshold (default 70%), or when you're on pace to hit a limit before it resets. It has
both bars, reset times, a pace warning, and a Refresh button. Optionally the status-bar icon is
the 5h percentage.

## Auto-refresh triggers (all optional, none poll)
- **Shade opened:** the tile's onStartListening fires when the panel opens; refreshes if the
  last try is older than N min.
- **Limit reset:** one inexact, non-waking alarm just after the next reset.
- **Unlock:** USER_PRESENT; only works while the app's process is alive.
- **Claude-use gate:** auto triggers only run if the Claude app was in the foreground within
  N min (needs Usage Access).

The app's Trigger log shows each trigger and whether it refreshed or why it skipped.

## Build
1. Open this folder in Android Studio and let it sync (Gradle 8.9 is set in the wrapper
   properties; let Studio generate the wrapper if it asks).
2. Run it on your phone (USB or wireless debugging), or use Build → Build APK and sideload it.

## First run
1. Open the app → **Sign in with Claude** → approve in the browser.
2. The page shows a code. Tap **Copy** and switch back to the app. It reads the code from the
   clipboard and finishes sign-in.
3. Tap **Add tile to Quick Settings** (Android 13+), or add it from the shade's edit (pencil) menu.

Tokens refresh automatically. The phone has its own sign-in, separate from Claude Code on your PC.

## Caveats
- This uses Claude Code's unofficial OAuth client and the undocumented
  `api.anthropic.com/api/oauth/usage` endpoint. Either can change or stop working.
- Sign-in requests Claude Code's full scope set (the authorize page rejects a narrower one).
  The app only uses the token to read usage, and the token never leaves the phone.
- Tokens live in app-private storage, which is excluded from backups.
