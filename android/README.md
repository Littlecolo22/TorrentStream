# TorrentStream Android app

This folder contains the native Android wrapper for the hosted TorrentStream web app.

## Features

- Loads the hosted TorrentStream site in a WebView.
- Opens direct HTTPS media URLs in AndroidX Media3 ExoPlayer.
- Saves provider downloads in app-private storage.
- Includes a native libtorrent4j engine for Android torrent downloads. It supports conventional TCP/UDP peers, UDP trackers, DHT and peer exchange, unlike browser-only WebTorrent.
- Selects the largest supported video file in a torrent and prioritizes it while downloading.
- Starts native torrent playback as soon as metadata is available, while ExoPlayer waits for verified pieces.\n- Keeps native downloads running in an Android foreground service with a progress notification when the app is minimized or the screen is off.\n- Requests notification permission on Android 13+ and restores the active magnet if Android recreates the service.

## Build

Open the `android` folder in Android Studio, allow Gradle sync, then build the app APK.

Requirements: JDK 17, Android SDK 35, and Android Gradle Plugin 8.7.3.

The current libtorrent4j 2.1.0-39 Android binaries require Android API 28 or newer, so the app's minimum SDK is 28.

## Torrent playback behavior

The website browser player still uses WebTorrent and therefore depends on WebRTC-capable peers. In the Android app, magnet downloads are routed through native libtorrent4j, which can connect to ordinary BitTorrent TCP/UDP peers and use DHT/PEX.

The Android native path uses libtorrent4j and a piece-aware Media3 data source. Playback can begin before the full file finishes downloading; ExoPlayer waits for each requested piece to be verified before reading it. The completed video is copied into App Downloads.

Downloads run in a foreground service and can continue while the app is minimized or the screen is off. The service persists the active magnet so Android can restore it if the service is recreated. Android may still stop foreground services under system restrictions, and this has not yet been validated on a physical device.

Progressive playback depends on peers supplying the requested pieces. If early or seek-target pieces are unavailable, playback can buffer. Browser playback still depends on WebRTC-capable peers; the Android native engine can use ordinary TCP/UDP peers, DHT and PEX.

## Privacy and storage

Torrent files are saved in the app's private storage. Removing the app deletes those files. Torrent providers and content are third-party; use only sources and media you are authorized to access.
