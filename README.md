# TorrentStream

A responsive media catalog and personal playback interface with a modular, user-configured Stremio-compatible addon manifest adapter.

## Download the Android APK

[**Download the latest Android APK**](https://github.com/Littlecolo22/TorrentStream/releases/tag/android-latest)

Open the link above on your Android phone, expand **Assets**, and tap **app-debug.apk**. If no APK is listed yet, open [GitHub Actions](https://github.com/Littlecolo22/TorrentStream/actions/workflows/build.yml) and wait for the latest main-branch build to finish successfully. The release is updated automatically after each successful main-branch Android build.

This is a debug APK intended for testing. Android may ask you to allow installation from your browser.

## Features

- Install and remove HTTPS addon manifests.
- Read addon catalog resources and search returned titles.
- Load metadata and stream resources for a selected catalog item.
- Play browser-compatible MP4/WebM and HLS sources (HLS uses hls.js).
- Keep provider configuration in browser local storage.
- Responsive React + Vite interface.
- Cloudflare Pages Function health endpoint at `/health`.

## Development

```bash
npm install
npm run dev
```

## Production build

```bash
npm run build
```

Vite writes the static site to `dist`.

## Cloudflare Pages

The Cloudflare Pages project is named `torrentstream` and is connected to this repository's `main` branch.

- Framework preset: Vite
- Build command: `npm run build`
- Build output directory: `dist`
- Root directory: repository root
- Functions directory: `functions/`
- Production URL: https://torrentstream-92n.pages.dev

New commits to `main` trigger production deployments. Pull requests and other branches use preview deployments. The repository includes `wrangler.toml` and a GitHub Actions workflow that runs adapter tests and verifies the production build output.

## Provider compatibility

Providers must expose a Stremio-compatible JSON manifest and allow cross-origin browser requests (CORS). Catalog, metadata, and stream resources are requested directly from the configured provider. TorrentStream does not proxy, host, index, or verify third-party content. It does not include a BitTorrent engine. Playback depends on the provider returning a direct, browser-compatible media URL and on the user having rights to access that content.

Use trusted providers and lawful media sources only. Never put provider secrets or private API keys in frontend code.

## External provider configuration

The Add-ons page includes a shortcut to the external [Torrentio configuration page](https://torrentio.strem.fun/configure). This shortcut only opens the third-party website; it does not import its configuration, install its add-on, or make its streams available automatically.

For a compatible provider that you are authorized to use:

1. Open its configuration page and choose the settings you need.
2. Copy the provider's generated HTTPS manifest URL, if one is provided.
3. Paste that URL into **Add-ons → Connect an add-on** in TorrentStream.
4. Use **Test connection** to check whether the manifest can be reached and validated.
5. Open one of the provider's catalogs to browse its available titles.

A successful manifest test does not guarantee that catalogs, stream links, or playback will work. Providers must allow browser CORS requests, and returned media URLs must be directly playable by the browser. TorrentStream does not include a torrent downloader or BitTorrent streaming engine. Use only content you are legally authorized to access.
