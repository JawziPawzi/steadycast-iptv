# Steadycast guide

How each part of the app works. To install it, see the [front page](../README.md#install).

- [Your first few minutes](#your-first-few-minutes)
- [How failover works](#how-failover-works)
- [When your provider is down](#when-your-provider-is-down)
- [When your subscription ends](#when-your-subscription-ends)
- [Remote](#remote)
- [Tidier channel names](#tidier-channel-names)
- [Hiding groups](#hiding-groups)
- [Groups and order of your own](#groups-and-order-of-your-own)
- [Channels near a ZIP code](#channels-near-a-zip-code)
- [Pause and rewind live TV](#pause-and-rewind-live-tv)
- [Catch-up](#catch-up)
- [Recording](#recording)
- [Movies and series](#movies-and-series)
- [Multiview](#multiview)
- [Locks](#locks)
- [Backups](#backups)
- [Open when the device starts](#open-when-the-device-starts)

## Your first few minutes

1. Choose **Add a server** and enter what your provider gave you: an Xtream address with a username and password, or the address of an M3U playlist.
2. Add a backup server to the same source if you have one. The app uses it when the first stops working.
3. Press OK on a channel to preview it, and again for full screen. Hold OK for more options.
4. Too many channels? Choose **Groups** in the guide and hide the ones you don't watch.

## How failover works

- A **source** is one provider account or playlist. It holds one or more servers, tried from top to bottom.
- The app switches when a stream errors, closes, or stalls for 15 seconds.
- A failed server is skipped for 60 seconds and rechecked every minute while the app is open.
- With **Return to primary** on, a recovered primary is used the next time you change channel. The app won't interrupt what you're watching.
- Backups with the same login use the same channel ids. Backups with their own login, and M3U backups, are matched by channel name, so names must be the same on both.
- Movies, episodes and recordings fail over too. A film picks up at the same place on the next server.
- After repeated failures on every server, it stops and offers **Try again**.

## When your provider is down

The app saves each source's channel list and guide, and shows them as soon as it opens. The latest ones load behind them.

If no server answers, you see the channels from last time, with a note saying when they're from. You can still play any channel whose stream works. The app checks again every minute while it's open.

- With an M3U playlist or your own guide address, the whole guide is saved.
- With an Xtream login, the guide is saved for the channels you've looked at, because the app asks for each one separately.
- Movies and series aren't saved, so they need a server that answers.

## When your subscription ends

**Settings > Servers > Manage servers** shows each login's end date. In the last 7 days the app also tells you when it opens. Backups with their own login are checked too, so you find out before you need them. Providers that don't send a date, and M3U links without a username and password in them, show nothing.

## Remote

The buttons match TiviMate's defaults.

| Button | Guide | Full screen |
|---|---|---|
| OK | Preview, then full screen | Info, controls and recent channels |
| Hold OK | Menu | Player menu |
| Left | Groups | Channel list; Left again for groups |
| Hold Left | Past programs, then day by day | Channel list with a small picture |
| Right | Next programs | Previous channel you watched |
| Hold Right | Next programs, then day by day | Program description |
| Up / Down | Previous / next row | Next / previous channel |
| Hold Up | Scroll | History |
| Hold Down | Scroll | Search |
| Channel + / − | Page up / down | Info about the next / previous channel; OK watches it |
| Play/Pause | Program description | Pause and play; hold to return to live |
| Rewind / fast forward | Page up / down | Skip back or forward |
| Numbers | Go to a channel number | Switch to a channel number |
| Back | Current programs, then groups, then the menu | Return to the guide |
| Hold Back | Return to full screen | Stop playback |

Change any of them except Back and the numbers in **Settings > Remote: TV guide** and **Settings > Remote: player**. A press and a hold are set separately. **Add a button** is for ones that aren't listed, such as the color buttons, and **Restore to defaults** puts everything back.

In a movie, episode or recording, Left and Right skip (hold to go faster) and OK opens the controls.

## The first group

On a TV, the guide opens on **Favorites**, or on all channels if you have no favorites. **Settings > TV guide > Open on group** changes that.

## Tidier channel names

**Settings > TV guide > Prefixes to remove** and **Suffixes to remove** turn `US: CNN FHD` into `CNN` everywhere in the app. Both list what they find in your channel names, so you can pick instead of typing. **Group prefixes to remove** and **Group suffixes to remove** do the same for group names, including movies and series. **Channel names editor** turns it all on or off. Failover, favorites and ZIP code search still go by the provider's names. To change one channel, hold OK on it and choose **Rename channel**.

## Hiding groups

Choose **Groups** in the guide to show or hide a provider's channel groups. Hidden groups disappear from the guide, search and channel up/down. Channels you've marked as favorites stay in Favorites. To keep just a few groups, choose **Hide all**, then turn on the ones you want.

## Groups and order of your own

Hold OK on a channel and choose **Add to a group** to make your own groups. They appear above the provider's. **Move channel** changes its place in a group, in Favorites, or among the provider's channels when **Settings > TV guide > Channel order** is set to Playlist order. **Undo channel moves** in the same place puts the provider's order back.

To move a whole group, hold OK on it and choose **Move group**. That works in the guide's groups, in **Manage groups**, and in Movies and Series. All channels and channel up/down follow the same order when **Channel order** is set to Playlist order. Groups your provider adds later go at the end. **Undo group moves** puts the provider's order back.

## Channels near a ZIP code

Type a US ZIP code in **Search** (on a phone, the box above the channel list) to see which of your channels you'd also get there: the stations within about 60 miles, plus the networks most cable systems carry and the area's sports channels. **Save as a group** keeps them in the guide.

- Playlists don't say which station a channel is, so it goes by name: a call sign (`WLS`), a network and city (`ABC 7 Chicago`), or just a network (`Grit`). Channels with vague names are missed.
- Exact lineups for each cable company aren't public, so the cable list is the same everywhere apart from regional sports.
- It works offline. Your ZIP code isn't sent anywhere.

The station list comes from [iptv-org/database](https://github.com/iptv-org/database) (public domain), ZIP code locations from the US Census through [us-zips](https://www.npmjs.com/package/us-zips), and city locations from [GeoNames](https://www.geonames.org) ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)). `tools/make_local_tv.py` rebuilds it.

## Pause and rewind live TV

The channel you're watching is kept on the device, up to 30 minutes by default. That takes roughly 1 to 4 GB an hour while you watch, and the space is freed when you change channel. It uses at most a third of the free space and turns itself off below 600 MB. Change or turn it off in **Settings > Playback**.

It works with MPEG-TS and with HLS that has a single quality. Other streams play as normal but can't be paused for long.

## Catch-up

Works where the provider keeps past programs: Xtream servers that mark a channel as archived, and M3U playlists with `catchup` tags (`default`, `append`, `shift`). Channels that have it show a clock icon. It fails over between servers like live TV does.

## Recording

Hold OK on a channel or program and choose **Record**, or use the controls while watching. Recordings start on time with the app closed, add a little before and after (**Settings > Recording**), and move to the next server if one drops. They can go to a USB drive.

- Each recording uses one of your provider's streams. If your account allows one at a time, you can't watch something else from it meanwhile.
- The device has to be on or in standby. One that's switched off at the wall records nothing, and the recording is marked as missed.
- Uninstalling the app deletes its recordings.

## Movies and series

These come from Xtream servers, and from playlist entries whose address is a video file or contains `/movie/` or `/series/`. Playlist episodes need a name like `Show S01E02`.

Both open on **For you**: rows of suggestions based on what you've watched and the ratings and dates your provider gives. Groups marked as another language are left out unless you watch something in them, and so are adult groups. Find those, and everything else, in the full list and the groups beside it. Hiding groups you don't want improves the suggestions. All of it is worked out on your device.

Hold OK on a group to hide or lock it. Locked groups stay out of the lists and search until you enter your PIN.

## Multiview

Choose **Watch in multiview** on a channel, or **Multiview** in the player's menu. Move the remote to pick which one you hear, and press OK for options. Each channel uses a stream and a video decoder, so some devices can only manage two.

## Locks

Set a PIN in **Settings > Parental controls**, then hold OK on a channel or group to lock it. This keeps children out of channels; it isn't protection against someone with access to the device's files or adb.

## Backups

**Settings > Backup > Automatic backup** saves your servers, favorites, groups and settings every day, every 3 days or every week. Choose a password the first time. You need it to restore, and nobody can recover it for you, so write it down.

- Backups are made while the app is open. If one is due while it's closed, it's made the next time you open it.
- They go to the device or a USB drive. The latest 5 are kept unless you change **Backups to keep**.
- **Restore an automatic backup** goes back to one of them.
- Uninstalling the app deletes them, on a USB drive too. Before you uninstall or move to another device, choose **Back up to a file** and save it somewhere else.
- Recordings and imported playlist files aren't included.

## Open when the device starts

Turn it on in **Settings > General**. Android 10 and later also need **Display over other apps** for this, and the app takes you there. On Fire TV, which has no such screen, run `adb shell appops set app.steadycast.player SYSTEM_ALERT_WINDOW allow`.
