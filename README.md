# Spindle

A small, retro-style music player for Android e-ink devices (built for the BOOX Palma 3) that plays from a Plex Media Server.

- Text menus: Music > Playlists / Artists / Albums / Songs, Shuffle Songs, Now Playing, Settings
- Drag around the wheel to scroll, tap the centre to select; MENU goes back
- Two wheel styles (Settings > Wheel), named after the generation that inspired them: 3rd Gen (a row of four keys above a plain wheel) or 1st/2nd Gen (a four-section ring). The centre button sits in the same place in both
- Background playback with notification controls (Media3 / ExoPlayer)
- E-ink friendly: greyscale, no animations, minimal redraws

## Screenshots

| Main menu (3rd Gen) | Now Playing | Long list | 1st/2nd Gen style |
|---|---|---|---|
| ![Main menu](docs/screenshots/menu-keys.png) | ![Now Playing](docs/screenshots/now-playing.png) | ![Artists](docs/screenshots/artists.png) | ![Ring style](docs/screenshots/menu-ring.png) |

Rendered at the Palma 3's resolution (824 x 1648) with the built-in Pixelify font. Regenerate with `./gradlew testReleaseUnitTest` (output in `app/build/previews`).

## Settings

- **Wheel**: 3rd Gen (four round keys above a plain scroll wheel) or 1st/2nd Gen (controls on a narrow outer band, scroll wheel inside)
- **Shading**: strength of the moulded shading (default 30%)
- **Tilt Shading**: shadows follow gravity via the accelerometer
- **Clicks / Click Sound**: vibration strength per wheel step, optional tick sound
- **Font**: cycle through the built-in fonts, or "Custom" (see below)
- **Shuffle / Repeat / Server / Sign Out**

## Sign in
On first launch Spindle shows a 4-letter code. Open https://plex.tv/link on another device, sign in and enter it. Spindle then lists the Plex servers your account can reach (including ones shared with you).

## Build
Requires JDK 17+ and the Android SDK (platform 35).

    ./gradlew assembleRelease

The release build is signed with the local debug key; use the same key for updates or Android will refuse to install over the old version.

## Fonts
Built-in fonts are under the SIL Open Font License (see app/src/main/assets/fonts/OFL.txt): Pixelify Sans, Chakra Petch, Jersey 10, Space Grotesk, VT323.
You can add your own font on the device: copy it to `Android/data/dev.spindle.player/files/font.ttf` (or `.otf`) and choose "Custom" in Settings > Font. Custom fonts are drawn 30% larger, which suits small pixel fonts.

For example, with the openly licensed [Silkscreen](https://fonts.google.com/specimen/Silkscreen) from Google Fonts and the Palma connected over USB:

    adb push Silkscreen-Regular.ttf /sdcard/Android/data/dev.spindle.player/files/font.ttf

Open Spindle once before pushing, so Android creates its folder.
