# Contributing

Bug reports and ideas are welcome. Use the [issue forms](https://github.com/iveyc905-cmd/steadycast-iptv/issues/new/choose), and search the open issues first.

**Never post your provider's address, username, password or playlist link.** Issues are public, and a playlist link usually contains your login. Check screenshots too.

## Changing the code

1. For anything bigger than a small fix, open an issue first so nobody's time is wasted.
2. Set up the project with [docs/building.md](docs/building.md).
3. Run `./gradlew testReleaseUnitTest` before you open a pull request, and add a test if you changed something in `core/`.
4. If you changed a screen, include a screenshot. Check it with a remote as well as by touch.

By opening a pull request, you agree that your change can be used, modified and released as part of Steadycast, under any license.

Requests to add channels, playlists or providers will be closed. Steadycast is only a player.
