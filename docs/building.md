# Building Steadycast

You need JDK 17 and the Android SDK (platform 35).

```sh
./gradlew assembleDebug            # An APK to try, in app/build/outputs/apk/debug
./gradlew testReleaseUnitTest      # The unit tests
```

## Where things are

| Path | Contents |
|---|---|
| `core/` | Servers, failover, Xtream, M3U, HLS, XMLTV, the live buffer, recording, ZIP code matching and guide layout. No Android code; covered by unit tests. |
| `PlayerController.kt`, `Timeshift.kt` | Playback, switching servers, pausing live TV |
| `RecordingService.kt`, `Recordings.kt` | Recording in the background and its schedule |
| `Library.kt`, `Multiview.kt` | Movies and series, several channels at once |
| `AppModel.kt`, `Store.kt` | App state and encrypted settings |
| `ui/` | Compose screens for TV and phone |

Run the unit tests with `./gradlew testReleaseUnitTest`. Starting the workflow by hand (**Actions > Build APK > Run workflow**) also runs the app on an emulated phone and TV against `ci/fake_server.py`, with one dead server, one that has broken streams and one that works, and saves screenshots.

Instrument Sans is used under the SIL Open Font License (`app/licenses/InstrumentSans-OFL.txt`).

## Publish a release

1. Raise `versionName` in `app/build.gradle.kts`.
2. Add a section for it at the top of `CHANGELOG.md`. That becomes the release's notes.
3. Push to `main`. GitHub builds and signs the APK, and publishes it as a release named after the version.

Pushes that don't change `versionName` still build an APK, under **Actions > Build APK > Artifacts**, but publish nothing.

## Set up a signing key

Android only installs an update if it has the same signature as the installed app. Without your own key, each build is signed differently, so you'd have to uninstall first and lose your servers.

```sh
keytool -genkeypair -storetype PKCS12 -keystore steadycast.keystore -alias tv -keyalg RSA -keysize 4096 -validity 10950
base64 < steadycast.keystore
```

Under **Settings > Secrets and variables > Actions**, add `KEYSTORE_BASE64` (the output above) and `KEYSTORE_PASSWORD`. Add `KEY_ALIAS` too if yours isn't `tv`. Back up the keystore and password outside this repo: if they're lost, the next version needs an uninstall.

## Set up Google Drive backups

Builds without a Google client leave out the Google Drive option. To add it, in the [Google Cloud console](https://console.cloud.google.com):

1. Create a project, then enable the **Google Drive API** for it.
2. In **Google Auth Platform**, fill in the app's name and contact address, and choose **External** as the audience.
3. Under **Data access**, add the scope `https://www.googleapis.com/auth/drive.file`.
4. Under **Audience**, publish the app. While it's in testing, only listed test users can sign in, and Google signs them out after 7 days.
5. Under **Clients**, create a client of the type **TVs and Limited Input devices**.

Then add its ID and secret to the repo's Actions secrets as `GOOGLE_CLIENT_ID` and `GOOGLE_CLIENT_SECRET`. Both end up inside the APK, where anyone can find them. They identify the app to Google but don't give access to anyone's Drive.
