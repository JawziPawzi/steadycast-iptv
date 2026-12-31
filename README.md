# Steadycast

A TV player for Android phones, Android TV and Fire TV: live channels, movies, series and recording. You add your own Xtream login or M3U playlist, plus as many backup servers as you like. If one stops responding, the app moves to the next.

- Live TV with a full guide, catch-up, reminders, favorites, and groups of your own
- Pause and rewind live TV
- Record now or on a schedule, with the app closed
- Movies and series that resume where you left them
- Type a ZIP code to find the local stations and cable channels in your lineup
- Multiview: up to four channels at once
- Parental locks, encrypted backups, themes and a remote you can remap

No servers, channels or playlists are included. Use it with sources you have the right to watch.

## How failover works

- A **source** is one provider account or playlist. It holds one or more servers, tried from top to bottom.
- The app switches when a stream errors, closes, or stalls for 15 seconds.
- A failed server is skipped for 60 seconds and rechecked every minute while the app is open.
- With **Return to primary** on, a recovered primary is used the next time you change channel. The app won't interrupt what you're watching.
- Backups with the same login use the same channel ids. Backups with their own login, and M3U backups, are matched by channel name, so names must be the same on both.
- Movies, episodes and recordings fail over too. A film picks up at the same place on the next server.
- After repeated failures on every server, it stops and offers **Try again**.

## Get the APK

Download it from **Releases**. Open the APK on a phone, or run `adb install steadycast-3.0.apk` for a TV.

After that, **Settings > About > Check for updates** in the app downloads and installs new versions. Android asks you to allow installs from Steadycast the first time. This needs the repo to be public.

Every push to `main` also builds one: open **Actions**, pick the latest **Build APK** run, and download `steadycast` under Artifacts. To publish a release, raise `versionName` in `app/build.gradle.kts` and push to `main`.

## Set up a signing key

Android only installs an update if it has the same signature as the installed app. Without your own key, each build is signed differently, so you'd have to uninstall first and lose your servers.

```sh
keytool -genkeypair -storetype PKCS12 -keystore steadycast.keystore -alias tv -keyalg RSA -keysize 4096 -validity 10950
base64 < steadycast.keystore
```

Under **Settings > Secrets and variables > Actions**, add `KEYSTORE_BASE64` (the output above) and `KEYSTORE_PASSWORD`. Add `KEY_ALIAS` too if yours isn't `tv`. Back up the keystore and password outside this repo: if they're lost, the next version needs an uninstall.

## Hiding groups

Choose **Groups** in the guide to show or hide a provider's channel groups. Hidden groups disappear from the guide, search and channel up/down. Channels you've marked as favorites stay in Favorites. To keep just a few groups, choose **Hide all**, then turn on the ones you want.

## Groups and order of your own

Hold OK on a channel and choose **Add to a group** to make your own groups. They appear above the provider's. **Move channel** changes its place in a group, in Favorites, or among the provider's channels when **Settings > TV guide > Channel order** is set to Playlist order. **Undo channel moves** in the same place puts the provider's order back.

## Channels near a ZIP code

Type a US ZIP code in **Search** (on a phone, the box above the channel list) to see which of your channels you'd also get there: the stations within about 60 miles, plus the networks most cable systems carry and the area's sports channels. **Save as a group** keeps them in the guide.

- Playlists don't say which station a channel is, so it goes by name: a call sign (`WLS`), a network and city (`ABC 7 Chicago`), or just a network (`Grit`). Channels with vague names are missed.
- Exact lineups for each cable company aren't public, so the cable list is the same everywhere apart from regional sports.
- It works offline. Your ZIP code isn't sent anywhere.

The station list comes from [iptv-org/database](https://github.com/iptv-org/database) (public domain), ZIP code locations from the US Census through [us-zips](https://www.npmjs.com/package/us-zips), and city locations from [GeoNames](https://www.geonames.org) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)). `tools/make_local_tv.py` rebuilds it.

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
| Rewind / fast forward | | Skip back or forward |
| Back | Press twice to exit | Return to the guide |

In a movie, episode or recording, Left and Right skip (hold to go faster) and OK opens the controls.

## Pause and rewind live TV

The channel you're watching is kept on the device, up to 30 minutes by default. That takes roughly 1 to 4 GB an hour while you watch, and the space is freed when you change channel. It uses at most a third of the free space and turns itself off below 600 MB. Change or turn it off in **Settings > Playback**.

It works with MPEG-TS and with HLS that has a single quality. Other streams play as normal but can't be paused for long.

## Recording

Hold OK on a channel or program and choose **Record**, or use the controls while watching. Recordings start on time with the app closed, add a little before and after (**Settings > Recording**), and move to the next server if one drops. They can go to a USB drive.

- Each recording uses one of your provider's streams. If your account allows one at a time, you can't watch something else from it meanwhile.
- The device has to be on or in standby. One that's switched off at the wall records nothing, and the recording is marked as missed.
- Uninstalling the app deletes its recordings.

## Movies and series

These come from Xtream servers, and from playlist entries whose address is a video file or contains `/movie/` or `/series/`. Playlist episodes need a name like `Show S01E02`.

Hold OK on a group to hide or lock it. Locked groups stay out of the lists and search until you enter your PIN.

## Multiview

Choose **Watch in multiview** on a channel, or **Multiview** in the player's menu. Move the remote to pick which one you hear, and press OK for options. Each channel uses a stream and a video decoder, so some devices can only manage two.

## Open when the device starts

Turn it on in **Settings > General**. Android 10 and later also need **Display over other apps** for this, and the app takes you there. On Fire TV, which has no such screen, run `adb shell appops set com.iveyc905.understudy SYSTEM_ALERT_WINDOW allow`.

## Catch-up

Works where the provider keeps past programs: Xtream servers that mark a channel as archived, and M3U playlists with `catchup` tags (`default`, `append`, `shift`). Channels that have it show a clock icon. It fails over between servers like live TV does.

## Locks

Set a PIN in **Settings > Parental controls**, then hold OK on a channel or group to lock it. This keeps children out of channels; it isn't protection against someone with access to the device's files or adb.

## Privacy

Logins are encrypted on the device with an Android Keystore key and left out of backups. There are no ads, analytics or trackers. Besides internet access, permissions are only for recording (alarms, a notification, staying awake) for opening at startup if you turn that on, and for installing an update when you ask for one. The app only contacts GitHub when you check for updates. Channel logos and posters load from the addresses your provider gives. Many providers use plain `http`, which sends your login unencrypted; the app says so when you add one.

## Code

| Path | Contents |
|---|---|
| `core/` | Servers, failover, Xtream, M3U, HLS, XMLTV, the live buffer, recording, ZIP code matching and guide layout. No Android code; covered by unit tests. |
| `PlayerController.kt`, `Timeshift.kt` | Playback, switching servers, pausing live TV |
| `RecordingService.kt`, `Recordings.kt` | Recording in the background and its schedule |
| `Library.kt`, `Multiview.kt` | Movies and series, several channels at once |
| `AppModel.kt`, `Store.kt` | App state and encrypted settings |
| `ui/` | Compose screens for TV and phone |

The package is still called `understudy`, an earlier name. Changing it would make Android treat updates as a different app.

Run the unit tests with `./gradlew testReleaseUnitTest`. Starting the workflow by hand (**Actions > Build APK > Run workflow**) also runs the app on an emulated phone and TV against `ci/fake_server.py`, with one dead server, one that has broken streams and one that works, and saves screenshots.

Instrument Sans is used under the SIL Open Font License (`app/licenses/InstrumentSans-OFL.txt`).
