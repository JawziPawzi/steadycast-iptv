<p align="center"><img src="docs/images/banner.png" alt="Steadycast: live TV that switches servers when one fails" width="100%"></p>

<p align="center">
  <a href="https://github.com/JawziPawzi/steadycast-iptv/releases/latest"><img src="https://img.shields.io/github/v/release/JawziPawzi/steadycast-iptv?label=version&color=2a9d8f" alt="Latest version"></a>
  <a href="https://github.com/JawziPawzi/steadycast-iptv/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/JawziPawzi/steadycast-iptv/build.yml?branch=main&label=build" alt="Build status"></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B-3d5a5f" alt="Android 6.0 or later">
</p>

<h3 align="center"><a href="https://github.com/JawziPawzi/steadycast-iptv/releases/latest/download/steadycast.apk">Download the APK</a></h3>
<p align="center"><a href="#install">How to install it</a> · <a href="docs/guide.md">Guide</a> · <a href="CHANGELOG.md">What's new</a> · <a href="https://github.com/JawziPawzi/steadycast-iptv/issues/new/choose">Report a problem</a></p>

Steadycast is a free IPTV player for Android phones, Android TV, Google TV and Fire TV. Add your own Xtream login or M3U playlist, and as many backup servers as you like. When a stream fails or freezes, it moves to the next server by itself.

> [!NOTE]
> Steadycast is only a player. It comes with no channels, playlists or servers, and doesn't sell or recommend any. Use it with sources you have the right to watch.

## What it does

| | |
|---|---|
| **Switches servers for you** | Backups for every provider, tried in the order you choose. Works for channels, movies and recordings. |
| **Full TV guide** | Catch-up, reminders, favorites, search, and groups and channel order of your own. |
| **Pause and rewind live TV** | 30 minutes back by default. |
| **Records** | Now or on a schedule, even with the app closed. Saves to the device or a USB drive. |
| **Movies and series** | Carry on where you stopped, then play the next episode. |
| **Finds your local channels** | Type a US ZIP code to see the local stations and cable networks in your playlist. |
| **Multiview** | Up to four channels at once. |
| **Parental controls** | A PIN for channels, groups, movies and series. |
| **Automatic backups** | To your own Google Drive, the device or a USB drive, locked with a password. |
| **No ads or tracking** | Your logins are encrypted on your device. |

## Screenshots

<p align="center">
  <img src="docs/images/tv-guide.png" width="49%" alt="The TV guide">
  <img src="docs/images/tv-multiview.png" width="49%" alt="Multiview with two channels">
  <img src="docs/images/tv-movies.png" width="49%" alt="Movies">
  <img src="docs/images/tv-failover.png" width="49%" alt="A message saying playback moved to a backup server">
</p>
<p align="center">
  <img src="docs/images/phone-live.png" width="24%" alt="Live channels on a phone">
  <img src="docs/images/phone-movies.png" width="24%" alt="Movies on a phone">
  <img src="docs/images/phone-series.png" width="24%" alt="A series with its episodes on a phone">
  <img src="docs/images/phone-recordings.png" width="24%" alt="Recordings on a phone">
</p>

The channels, programs and movies shown are made up.

## Install

Steadycast isn't in an app store, so Android asks you to allow the install once.

**Phone or tablet**

1. On the phone, open [the download](https://github.com/JawziPawzi/steadycast-iptv/releases/latest/download/steadycast.apk).
2. Open the file. If Android asks, allow installs from your browser, then go back and choose **Install**.

**Android TV, Google TV or Fire TV**

1. Install **Downloader** (by AFTVnews) from the TV's app store.
2. In the TV's settings, find **Install unknown apps** and turn it on for Downloader. On Fire TV it's under **My Fire TV > Developer options**. If you don't see Developer options, open **About** and press OK on the device's name seven times.
3. In Downloader, enter this address, then choose **Install**:

   ```
   github.com/JawziPawzi/steadycast-iptv/releases/latest/download/steadycast.apk
   ```

Newer Fire TV sticks that run **Vega OS** instead of Fire OS can't install Android apps, so Steadycast doesn't work on them. **Settings > My Fire TV > About** shows which one you have.

**With a computer:** `adb install steadycast.apk`

**Updates:** in the app, open **Settings > About > Check for updates**. Your servers and settings stay.

## Common questions

**Where do I get channels?** From your own provider or playlist. Steadycast can't supply or suggest one.

**A channel won't play.** Try it with the same login in another player. If it fails there too, the problem is with the provider. If it only fails here, [report it](https://github.com/JawziPawzi/steadycast-iptv/issues/new?template=bug.yml).

**Can I watch one channel and record another?** Yes, if your provider allows two streams at once.

**"App not installed" when updating.** The installed copy was signed with a different key, which happens with test builds. Back up in Settings, uninstall, install the new one, then restore.

**Does it work on iPhone, Roku or Samsung TVs?** No, only on Android.

The [guide](docs/guide.md) covers the remote's buttons, recording, groups, locks and everything else.

## Privacy

Steadycast has no ads, analytics or accounts. It contacts the servers you add, plus GitHub when you check for updates. Details are in the [privacy policy](PRIVACY.md).

## For developers

Steadycast is written in Kotlin with Jetpack Compose and Media3. [Building it](docs/building.md) covers the code, tests, signing and releases. [Contributing](CONTRIBUTING.md) covers how to help.

## License

Copyright © 2026 JawziPawzi. All rights reserved. You're welcome to install and use the app and read its code. Reusing the code or publishing your own version needs permission first. The parts listed under Credits keep their own licenses.

## Credits

- Station list: [iptv-org/database](https://github.com/iptv-org/database) (public domain)
- ZIP code locations: US Census, through [us-zips](https://www.npmjs.com/package/us-zips)
- City locations: [GeoNames](https://www.geonames.org) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/))
- Typeface: Instrument Sans ([SIL Open Font License](app/licenses/InstrumentSans-OFL.txt))
