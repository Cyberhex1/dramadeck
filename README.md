<p align="center"><img src="docs/icon.png" width="140" alt="DramaDeck icon"></p>

# DramaDeck

Watch the short dramas on [dramatip.net](https://dramatip.net) on a Fire TV, with the remote, and keep a list of the ones you want to watch. A companion phone app searches the site, saves dramas to your list and starts them on the TV.

Not affiliated with DramaTip. DramaDeck shows the site's own pages and videos; it hosts nothing.

## The two apps

| App | For | File |
|---|---|---|
| **DramaDeck** (TV) | Fire TV / Android TV | `DramaDeck-TV-legacy-armeabi-v7a.apk` for Fire OS 5–6 (e.g. Fire TV Stick 4K 1st gen), `DramaDeck-TV-armeabi-v7a.apk` for Fire OS 7–8, `DramaDeck-TV-arm64-v8a.apk` for 64-bit Android TVs |
| **DramaDeck Phone** | Android phones (Android 7+) | `DramaDeck-Phone.apk` |

If the TV installer says "There was a problem parsing the package", use the legacy file.

## TV app

- **Home**: Continue watching, My List, then Trending, New releases, Most watched and genre rows. **Search** and **Genres** in the top bar.
- **Drama page**: cover, summary, Play / Resume, + My List, and every episode.
- **Player**: the episode's vertical video fills the screen height; the rest of the site is hidden. The next episode starts by itself, and where you stopped is remembered.
- **Profiles** ("Who's watching?"): each has its own My List and Continue watching.
- **Ad blocking**: uBlock Origin installs itself on first launch; the player also refuses pop-ups and redirects to other sites. Settings → Ad blocking turns it off or updates it.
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
| Playing | Down or Menu | Episode menu: episodes, previous/next, restart, My List |
| Playing | Back | Stop and go back |

## Phone app

- **Discover** and **Search** the site, open a drama, **Save to My List**.
- **TV tab**: finds DramaDeck TVs on your Wi-Fi. On the TV open Settings → Phone app → Show code, then pick the TV on the phone, type the code and choose whose list (profile) the phone saves to.
- After pairing, My List syncs both ways whenever the phone app opens or you save something (the TV app has to be open). Removing a drama on either side removes it on both.
- **Play on TV** starts a drama (or a chosen episode) on the TV.

## Building

JDK 17 and the Android SDK (platform 37.2). Release signing reads `keystore.properties` next to this file (not in git).

```powershell
.\gradlew.bat :tv:assembleLegacyDebug :phone:assembleDebug   # debug APKs
.\gradlew.bat :tv:dist :phone:dist                            # release APKs with their release names in .\dist
```

Modules: `core` (reading the site, models, poster loading, updates), `tv`, `phone`. The TV player is a small built-in WebExtension in `tv/src/main/assets/player`.

## License

MPL-2.0. GeckoView © Mozilla (MPL-2.0). uBlock Origin is downloaded from addons.mozilla.org at first launch (GPL-3.0, © Raymond Hill).
