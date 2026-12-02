<p align="center"><img src="docs/icon.png" width="140" alt="DramaDeck icon"></p>

# DramaDeck

Watch the short dramas on [dramatip.net](https://dramatip.net) on a Fire TV, with the remote, and keep a list of the ones you want to watch. Scan a QR code on the TV to browse, search and save dramas on your phone and start them on the TV; there is nothing to install on the phone.

Not affiliated with DramaTip. DramaDeck plays the site's own videos; it hosts nothing.

## Install

| File | For |
|---|---|
| `DramaDeck-TV-legacy-armeabi-v7a.apk` | Fire OS 5–6 (e.g. Fire TV Stick 4K 1st gen) |
| `DramaDeck-TV-armeabi-v7a.apk` | Fire OS 7–8 |
| `DramaDeck-TV-arm64-v8a.apk` | 64-bit Android TVs |

If the TV installer says "There was a problem parsing the package", use the legacy file.

## TV app

- **Home**: Continue watching, My List, then Trending, New releases, Most watched and genre rows. **Search**, **Genres** and **Phone** in the top bar.
- **Drama page**: cover, summary, Play / Resume, **Watch as a movie**, + My List, and every episode.
- **Player**: episodes play in Android's own video player (hardware decoding, best quality the TV can show, subtitles). The next episode is found while the current one plays, so it follows without a pause, and where you stopped is remembered. If an episode can't be played that way, the site's own player takes over.
- **Watch as a movie**: the whole drama plays as one film, with one clock and progress bar and no episode titles. Skipping runs across episodes. Down → Watch as episodes switches back.
- **Profiles** ("Who's watching?"): each has its own My List and Continue watching.
- **Ad blocking**: uBlock Origin installs itself on first launch; pages are kept to the drama site. Settings → Ad blocking turns it off or updates it.
- **Updates**: Settings → Updates installs new releases from this repository.

### Remote

| Where | Button | Does |
|---|---|---|
| Menus | D-pad / Select | Move / open |
| On a poster | Menu | Open the drama's page (Select on Continue watching resumes playing) |
| Playing | Select, Play/Pause | Pause / play |
| Playing | Left / Right | Back / forward 10 s (hold to go faster) |
| Playing | Rewind / Fast-forward | Back / forward 30 s |
| Playing | Up | Show title, episode and time |
| Playing | Down or Menu | Menu: episodes, previous/next, restart, movie or episodes, My List |
| Playing | Back | Stop and go back |

## Phone

On the TV choose **Phone** (top bar, or Settings → Phone) and scan the QR code with the phone's camera. The phone has to be on the same Wi-Fi. The page that opens lets you:

- **Discover** and **Search** the site, open a drama, add it to **My List** (the TV's list for the chosen profile).
- **Play on TV** / **Resume on TV**, a chosen episode, or **Watch as a movie**.

The TV app has to be open for the phone page to work. Settings → Phone → Reset disconnects phones until they scan again.

## Building

JDK 17 and the Android SDK (platform 37.2). Release signing reads `keystore.properties` next to this file (not in git).

```powershell
.\gradlew.bat :tv:assembleLegacyDebug   # debug APK for Fire OS 5–6
.\gradlew.bat :tv:dist                  # release APKs with their release names in .\dist
```

Modules: `core` (reading the site, models, poster loading, updates) and `tv`. The phone page is `tv/src/main/assets/web/index.html`, served by the TV on port 8642. The player extension in `tv/src/main/assets/player` finds each episode's video on the site and runs the fallback web player.

## License

MPL-2.0. GeckoView © Mozilla (MPL-2.0). Media3 ExoPlayer © Google (Apache-2.0). ZXing (Apache-2.0). uBlock Origin is downloaded from addons.mozilla.org at first launch (GPL-3.0, © Raymond Hill).
