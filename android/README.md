# TorrentStream Android app

This folder contains the native Android wrapper for the hosted TorrentStream web app.

## Features

- Loads the hosted TorrentStream site in a WebView.
- Opens direct HTTPS media URLs in AndroidX Media3 ExoPlayer.
- Saves provider downloads in app-private storage.
- Includes a native libtorrent4j engine for Android torrent downloads. It supports conventional TCP/UDP peers, UDP trackers, DHT and peer exchange, unlike browser-only WebTorrent.
- Selects the largest supported video file in a torrent and prioritizes it while downloading.
- Plays completed native torrent downloads from the app's Downloads page.

## Build

Open the `android` folder in Android Studio, allow Gradle sync, then build the app APK.

Requirements: JDK 17, Android SDK 35, and Android Gradle Plugin 8.7.3.

The current libtorrent4j 2.1.0-39 Android binaries require Android API 28 or newer, so the app's minimum SDK is 28.

## Torrent playback behavior

The website browser player still uses WebTorrent and therefore depends on WebRTC-capable peers. In the Android app, magnet downloads are routed through native libtorrent4j, which can connect to ordinary BitTorrent TCP/UDP peers and use DHT/PEX.

The native path currently downloads and verifies the selected video file before it appears in App Downloads. Tap the saved file to play it with ExoPlayer. Progressive play-before-download-completes is not implemented yet.

The native torrent engine runs while the app process remains alive. Background downloading after the app is closed is not enabled yet. Progressive playback depends on peers supplying the early pieces in order; slow or unavailable pieces can cause buffering.

## Privacy and storage

Torrent files are saved in the app's private storage. Removing the app deletes those files. Torrent providers and content are third-party; use only sources and media you are authorized to access.
