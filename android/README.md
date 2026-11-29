# TorrentStream Android app

This folder contains a native Android wrapper for the hosted TorrentStream web app.

## Features
- Loads the hosted TorrentStream site in a WebView.
- Exposes a restricted JavaScript bridge for HTTPS media URLs.
- Opens direct HTTPS media URLs in AndroidX Media3 ExoPlayer.
- Offers Android's installed-player chooser (for example VLC or MX Player).

## Build
Open the `android` folder in Android Studio, allow Gradle sync, then build the app APK.

Requirements: JDK 17, Android SDK 35, and Android Gradle Plugin 8.7.3.

## Playback limitations
The native bridge currently accepts direct HTTPS media URLs only. HLS/DASH support depends on the stream format and ExoPlayer's available modules. Magnet links, browser blob URLs, and WebTorrent peer streams cannot be passed to another Android player by URL; they continue to use the website's browser player. Some providers may block playback outside their own app or require headers/cookies that are not forwarded by the basic bridge.
