# Radio Argentina

An Android app for listening to Argentine radio stations while driving, with Android Auto support.

- A curated list of Argentine stations whose streams are tested before they're added. It's in [`web/stations.json`](web/stations.json). You can search them, browse by province, and keep favorites and recently played stations.
- **Android Auto:** Favorites, Popular, Provinces and Recent tabs, search, and voice requests ("play Radio Mitre on Radio Argentina"). Next and previous on the steering wheel move through the list you picked the station from.
- **Built for driving:** it keeps retrying through dead zones for about 10 minutes, rejoins a station when its server drops the connection, and uses the saved station list so a weak signal doesn't hold up playback.
- Shows the current song for stations that send titles (ICY metadata).
- The car or headset play button resumes the last station.

## Download

**Android:** get the APK from the [latest release](https://github.com/dasaint80/radio-argentina/releases/latest). It needs Android 8.0 or later.

## Windows / web version

**https://dasaint80.github.io/radio-argentina/** is the same station list, search, provinces and favorites in the browser. To install it as a Windows app, open it in Edge or Chrome and click **Install app** (or use the install icon in the address bar). It gets its own window and Start menu entry, with no admin rights needed. Media keys and the Windows media controls work.

- Keys: Space plays or pauses, N and P change station, / searches.
- Browsers block insecure `http://` streams on secure pages, so any such stations are Android-only.
- Browsers can't read song titles from these streams.

## Station list

Both apps load `stations.json` from this site (https://dasaint80.github.io/radio-argentina/stations.json), so stations can be fixed or added without a new APK. The APK also ships with a copy in `app/src/main/assets/stations.json` for its first start and for when it's offline.

Each entry looks like this: `{ "id", "name", "url", "logo", "province", "band", "hls", "rank" }`. `rank` orders the Popular tab, with higher being more popular. The stations and their stream links come from [myradioenvivo.ar](https://myradioenvivo.ar/), and provinces are matched against the listings on [radios-argentinas.org](https://www.radios-argentinas.org/). Every stream is checked before it goes in.

The code is in [`web/`](web/) and is plain HTML, CSS and JavaScript, plus [hls.js](https://github.com/video-dev/hls.js) (Apache-2.0) for HLS streams. Every push to `web/` is deployed by `.github/workflows/pages.yml`. To try it locally, run `python -m http.server --directory web`.

## Build

Requires JDK 17, Gradle 8.11.1 and the Android SDK (platform 35, build-tools 35). Point `local.properties` at your SDK, for example `sdk.dir=C\:\\Android\\sdk`, then run:

```
gradle assembleRelease
```

The APK is written to `app/build/outputs/apk/release/`. Without the `ANDROID_KEYSTORE_FILE`, `ANDROID_KEYSTORE_PASSWORD` and `ANDROID_KEY_ALIAS` environment variables, it is signed with the debug key.

Published APKs are built with `bash build-release.sh`, which signs with the release key. The key is kept outside this repo, and the build fails rather than falling back to the debug key. Release APKs from 0.1.2 on are signed with the certificate whose SHA-256 is `11:18:EE:79:6B:C3:37:2B:D8:CF:17:A1:94:B6:6B:E0:F8:C3:09:7E:A7:B4:AE:80:61:D5:4B:64:BA:34:D1:E2`.

## Android Auto with a sideloaded APK

Android Auto only lists apps from the Play Store unless you enable unknown sources:

1. In Android Auto's settings, tap the version number until developer mode turns on.
2. From the ⋮ menu, open **Developer settings** and turn on **Unknown sources**.

## Code

- `Radio.kt`: the station catalogue (`stations.json` with an on-disk cache and a bundled copy), search, favorites and recently played.
- `PlaybackService.kt`: a Media3 `MediaLibraryService` that does playback, reconnecting, song titles, and the browse tree and search for Android Auto.
- `MainActivity.kt` and `ui/RadioScreen.kt`: the phone UI (Jetpack Compose).

## License

MIT. See [LICENSE](LICENSE). The MIT licence covers the app's code. The stations' names, logos and streams belong to the broadcasters.
