# Understudy

Named for the stand-in who goes on when the lead can't.

A live TV player for Android phones, Android TV and Fire TV. You add your own Xtream login or M3U playlist, plus as many backup servers as you like. If one stops responding, the app moves to the next.

No servers, channels or playlists are included. Use it with sources you have the right to watch.

## How failover works

- A **source** is one provider account or playlist. It holds one or more servers, tried from top to bottom.
- The app switches when a stream errors, closes, or stalls for 15 seconds.
- A failed server is skipped for 60 seconds and rechecked every minute while the app is open.
- With **Return to primary** on, a recovered primary is used the next time you change channel. The app won't interrupt what you're watching.
- Backups with the same login use the same channel ids. Backups with their own login, and M3U backups, are matched by channel name, so names must be the same on both.
- After repeated failures on every server, it stops and offers **Try again**.

## Get the APK

Every push to `main` builds one. Open **Actions**, pick the latest **Build APK** run, and download `understudy` under Artifacts.

To install: unzip it, then open the APK on a phone, or run `adb install app-release.apk` for a TV.

## Set up a signing key

Android only installs an update if it has the same signature as the installed app. Without your own key, each build is signed differently, so you'd have to uninstall first and lose your servers.

```sh
keytool -genkeypair -keystore release.keystore -alias tv -keyalg RSA -keysize 4096 -validity 10000
base64 < release.keystore
```

Under **Settings > Secrets and variables > Actions**, add `KEYSTORE_BASE64` (the output above), `KEYSTORE_PASSWORD` and `KEY_ALIAS` (`tv`). Use the same password for the keystore and key. Back the keystore up outside this repo.

## Hiding groups

Choose **Groups** in the guide to show or hide a provider's channel groups. Hidden groups disappear from the guide, search and channel up/down. Channels you've marked as favorites stay in Favorites. To keep just a few groups, choose **Hide all**, then turn on the ones you want.

## Remote

| Where | Button | Does |
|---|---|---|
| Guide | OK | Preview the channel; press again for full screen |
| Full screen | Up / Down | Next or previous channel |
| Full screen | OK | Show what's on |
| Full screen | Back | Return to the guide |

## Privacy

Logins are encrypted on the device with an Android Keystore key and left out of backups. There are no ads, analytics or trackers, and the only permission is internet access. Many providers use plain `http`, which sends your login unencrypted; the app says so when you add one.

## Code

| Path | Contents |
|---|---|
| `core/` | Servers, failover, Xtream, M3U, XMLTV and guide layout. No Android code; covered by unit tests. |
| `PlayerController.kt` | Playback and switching servers |
| `AppModel.kt`, `Store.kt` | App state and encrypted settings |
| `ui/` | Compose screens for TV and phone |

Run the unit tests with `./gradlew testReleaseUnitTest`. Starting the workflow by hand (**Actions > Build APK > Run workflow**) also runs the app on an emulated phone and TV against `ci/fake_server.py`, with one dead server, one that has broken streams and one that works, and saves screenshots.

## Not built yet

Movies, series, catch-up and recording.

Instrument Sans is used under the SIL Open Font License (`FONT-LICENSE.txt`).
