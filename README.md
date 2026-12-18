# Monochrome Extension for Echo

An Echo music extension that brings [Monochrome](https://monochrome.st) into the Echo app: browse new releases and genres, search, explore artists and albums, start radios, and play lossless (FLAC) audio.

[![Latest Release](https://img.shields.io/github/v/release/kadirmetin/echo-monochrome-extension?style=flat-square)](https://github.com/kadirmetin/echo-monochrome-extension/releases/latest)

## Features

- **Home**: new releases, popular tracks and popular albums, for all music or one genre
- **Search**: songs, artists and albums
- **Artists**: popular tracks, albums, singles & EPs, compilations and similar artists
- **Albums**: full track lists and related albums
- **Radio**: endless radio from any track, album or artist
- **Quality**: Lossless (FLAC), High or Low, from the extension settings

## Playback

Browsing works right away. To play music, Monochrome needs one of these:

- **Quick check (default):** the first time you play something, Echo opens Monochrome's own check page for a moment. Most of the time it passes on its own; sometimes it asks you to tap once. After that, playback works for several hours before the check comes back.
- **API key (optional):** with a Monochrome API key, the check is skipped.

### Getting an API key

API keys are in beta and currently only available to Monochrome supporters.

1. Join Monochrome's Discord: https://discord.gg/bSC5EJYVgp
2. Become a supporter.
3. Generate your key in the **#🌐│api** channel. It looks like `mk.1799999999.yourname.XXXX`.
4. In Echo: **Extensions → Monochrome → Settings**, paste it into **Monochrome API key**.

Keys are for personal use only: don't share your key or post it anywhere. Leaked keys get revoked. See Monochrome's [usage policy](https://docs.monochrome.st/guide.md) (section 7).

## Installation

Ensure you have Echo installed on your device before proceeding. Currently it's only possible to get it from [Discord](https://discord.gg/J3WvbBUU8Z).

### Auto

1. Open Echo and go to **Extensions**.
2. Tap **Add**, paste `https://raw.githubusercontent.com/kadirmetin/echo-monochrome-extension/main/extensions.json` into the link field.
3. Select **Monochrome** and tap **Add**.

### Manual

1. Download the latest `.eapk` from the [releases page](https://github.com/kadirmetin/echo-monochrome-extension/releases/latest).
2. Open it and choose **Echo** to install the extension.

## Acknowledgements

- Powered by [Monochrome](https://monochrome.st), see its [API documentation](https://docs.monochrome.st)
- [Echo](https://github.com/brahmkshatriya/echo), the extension-based music player by [@brahmkshatriya](https://github.com/brahmkshatriya)
- [echo-spotify-extension](https://github.com/brahmkshatriya/echo-spotify-extension), reference implementation
