# TorrentStream

A responsive media catalog and personal playback interface with a modular, user-configured Stremio-compatible addon manifest adapter.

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

- Framework preset: Vite
- Build command: `npm run build`
- Build output directory: `dist`
- Functions directory: `functions/`

The repository includes `wrangler.toml` and a GitHub Actions build workflow. Connect this repository to Cloudflare Pages to deploy.

## Provider compatibility

Providers must expose a Stremio-compatible JSON manifest and allow cross-origin browser requests (CORS). Catalog, metadata, and stream resources are requested directly from the configured provider. TorrentStream does not proxy, host, index, or verify third-party content. It does not include a BitTorrent engine. Playback depends on the provider returning a direct, browser-compatible media URL and on the user having rights to access that content.

Use trusted providers and lawful media sources only. Never put provider secrets or private API keys in frontend code.
