# Steadycast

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

Every push to `main` builds one. Open **Actions**, pick the latest **Build APK** run, and download `steadycast` under Artifacts.

To install: unzip it, then open the APK on a phone, or run `adb install app-release.apk` for a TV.

## Set up a signing key

Android only installs an update if it has the same signature as the installed app. Without your own key, each build is signed differently, so you'd have to uninstall first and lose your servers.

```sh
keytool -genkeypair -storetype PKCS12 -keystore steadycast.keystore -alias tv -keyalg RSA -keysize 4096 -validity 10950
base64 < steadycast.keystore
```

Under **Settings > Secrets and variables > Actions**, add `KEYSTORE_BASE64` (the output above) and `KEYSTORE_PASSWORD`. Add `KEY_ALIAS` too if yours isn't `tv`. Back up the keystore and password outside this repo: if they're lost, the next version needs an uninstall.

## Hiding groups

Choose **Groups** in the guide to show or hide a provider's channel groups. Hidden groups disappear from the guide, search and channel up/down. Channels you've marked as favorites stay in Favorites. To keep just a few groups, choose **Hide all**, then turn on the ones you want.

## Remote

| Button | Guide | Full screen (can be changed in Settings, Remote) |
|---|---|---|
| OK | Preview, then full screen | Info and controls |
| Hold OK | Channel options | Menu |
| Left | Earlier, then the groups panel | Channel list |
| Right | Later | Last watched channel |
| Up / Down | Move | Next / previous channel |
| Hold Up / Down | Scroll | Recent channels / search |
| Hold Left / Right | Scroll | TV guide / program list |
| Numbers | | Go to a channel number |
| Rewind / fast forward | | Skip, in catch-up |
| Back | Press twice to exit | Return to the guide |

## Catch-up

Works where the provider keeps past programs: Xtream servers that mark a channel as archived, and M3U playlists with `catchup` tags (`default`, `append`, `shift`). Channels that have it show a clock icon. It fails over between servers like live TV does.

## Locks

Set a PIN in **Settings > Parental controls**, then hold OK on a channel or group to lock it. This keeps children out of channels; it isn't protection against someone with access to the device's files or adb.

## Privacy

Logins are encrypted on the device with an Android Keystore key and left out of backups. There are no ads, analytics or trackers, and the only permission is internet access. Channel logos load from the addresses in your playlist. Many providers use plain `http`, which sends your login unencrypted; the app says so when you add one.

## Code

| Path | Contents |
|---|---|
| `core/` | Servers, failover, Xtream, M3U, XMLTV and guide layout. No Android code; covered by unit tests. |
| `PlayerController.kt` | Playback and switching servers |
| `AppModel.kt`, `Store.kt` | App state and encrypted settings |
| `ui/` | Compose screens for TV and phone |

The package is still called `understudy`, an earlier name. Changing it would make Android treat updates as a different app.

Run the unit tests with `./gradlew testReleaseUnitTest`. Starting the workflow by hand (**Actions > Build APK > Run workflow**) also runs the app on an emulated phone and TV against `ci/fake_server.py`, with one dead server, one that has broken streams and one that works, and saves screenshots.

## Not built yet

Movies, series, recording, pausing live TV, multiview, starting on boot, custom groups and manual channel order.

Instrument Sans is used under the SIL Open Font License (`FONT-LICENSE.txt`).
