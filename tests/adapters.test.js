import test from 'node:test';
import assert from 'node:assert/strict';
import { normalizeManifest, loadManifest, getCatalogUrl, fetchCatalog } from '../src/adapters/manifest.js';
import { fetchMeta, fetchStreams, normalizeStream, inspectStream, supportsResource } from '../src/adapters/resources.js';
import { translateMediaItemToEnglish, translateStreamLabelsToEnglish } from '../src/adapters/translation.js';

test('normalizes a manifest and keeps only supported resources', () => {
  const addon = normalizeManifest({
    id: 'org.example.media', name: 'Example Media',
    resources: ['catalog', 'unknown', { name: 'meta' }, { name: 'stream' }, { name: 'subtitles' }],
    types: ['movie'], catalogs: [{ type: 'movie', id: 'popular', name: 'Popular' }]
  }, 'https://media.example/manifest.json');
  assert.deepEqual(addon.resources, ['catalog', { name: 'meta' }, { name: 'stream' }, { name: 'subtitles' }]);
  assert.equal(addon.baseUrl, 'https://media.example/');
  assert.equal(addon.catalogs[0].id, 'popular');
});

test('rejects incomplete manifests', () => {
  assert.throws(() => normalizeManifest({ name: 'Missing id' }, 'https://x.example/manifest.json'), /provider id and name/);
});

test('rejects non-HTTPS manifest URLs before fetching', async () => {
  await assert.rejects(loadManifest('http://media.example/manifest.json'), /must use HTTPS/);
});

test('loads an HTTPS manifest', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => ({ ok: true, json: async () => ({ id: 'x', name: 'X', resources: ['catalog'] }) });
  try {
    const addon = await loadManifest('https://media.example/manifest.json');
    assert.equal(addon.id, 'x');
  } finally { globalThis.fetch = originalFetch; }
});

test('builds encoded catalog URLs and fetches catalog metadata', async () => {
  const addon = { baseUrl: 'https://media.example/', resources: ['catalog'] };
  assert.equal(getCatalogUrl(addon, { type: 'movie', id: 'a b' }), 'https://media.example/catalog/movie/a%20b.json');
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => ({ ok: true, json: async () => ({ metas: [{ id: 'one' }] }) });
  try { assert.deepEqual(await fetchCatalog(addon, { type: 'movie', id: 'popular' }), [{ id: 'one' }]); }
  finally { globalThis.fetch = originalFetch; }
});

test('fetches metadata and streams from declared resources', async () => {
  const addon = { baseUrl: 'https://media.example/', resources: ['meta', 'stream'] };
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async url => ({ ok: true, json: async () => String(url).includes('/meta/') ? { meta: { id: 'm1' } } : { streams: [{ url: 'https://cdn.example/video.m3u8' }] } });
  try {
    assert.deepEqual(await fetchMeta(addon, 'movie', 'm1'), { id: 'm1' });
    assert.equal((await fetchStreams(addon, 'movie', 'm1')).length, 1);
  } finally { globalThis.fetch = originalFetch; }
});

test('filters unsafe or malformed stream URLs', () => {
  assert.equal(normalizeStream({ url: 'javascript:alert(1)' }), null);
  assert.equal(normalizeStream({ url: 'not a URL' }), null);
  assert.equal(normalizeStream({ url: 'https://cdn.example/video.mp4', name: 'Direct video' }).title, 'Direct video');
});


test('matches stream providers by declared media types and ID prefixes', () => {
  const provider = { types: ['movie'], resources: [{ name: 'stream', types: ['movie'], idPrefixes: ['tt'] }] };
  assert.equal(supportsResource(provider, 'stream', 'movie', 'tt123'), true);
  assert.equal(supportsResource(provider, 'stream', 'series', 'tt123'), false);
  assert.equal(supportsResource(provider, 'stream', 'movie', 'kitsu:123'), false);
  assert.equal(supportsResource(provider, 'catalog', 'movie', 'tt123'), false);
});

test('allows unrestricted stream resources when no type or ID filters are declared', () => {
  assert.equal(supportsResource({ resources: ['stream'] }, 'stream', 'movie', 'tt123'), true);
});


test('accepts direct HTTP URLs without extensions and detects DASH', () => {
  const direct = inspectStream({ url: 'https://cdn.example/play?id=42', mimeType: 'video/mp4' });
  assert.equal(direct.stream.format, 'video/mp4');
  const dash = inspectStream({ url: 'https://cdn.example/manifest.mpd' });
  assert.equal(dash.stream.format, 'DASH');
});

test('recognizes browser torrent streams and explains unsupported entries', () => {
  const torrent = inspectStream({ infoHash: '0123456789abcdef0123456789abcdef01234567', fileIdx: 0 });
  assert.equal(torrent.stream.kind, 'torrent');
  assert.equal(torrent.stream.infoHash, '0123456789abcdef0123456789abcdef01234567');
  assert.match(inspectStream({ infoHash: 'abcdef', fileIdx: 0 }).reason, /info-hash.*invalid/);
  assert.match(inspectStream({ url: 'magnet:?xt=urn:btih:abcdef' }).reason, /info-hash/);
  assert.match(inspectStream({ externalUrl: 'https://example.com/watch' }).reason, /external page/);
  assert.match(inspectStream({ title: 'Missing URL' }).reason, /No direct media URL/);
});

test('keeps WebTorrent-compatible trackers from Stremio source metadata', () => {
  const hash = '0123456789abcdef0123456789abcdef01234567';
  const result = inspectStream({
    infoHash: hash,
    sources: ['tracker:wss://tracker.custom.example/announce', 'tracker:udp://tracker.example:80/announce']
  });
  assert.equal(result.stream.kind, 'torrent');
  assert.ok(result.stream.announce.includes('wss://tracker.custom.example/announce'));
  assert.ok(result.stream.announce.includes('wss://tracker.openwebtorrent.com'));
  assert.ok(result.stream.announce.includes('wss://tracker.webtorrent.dev'));
  assert.ok(!result.stream.announce.some(url => url.startsWith('udp:')));
});

test('extracts WebSocket trackers embedded in magnet links', () => {
  const hash = '0123456789abcdef0123456789abcdef01234567';
  const magnet = 'magnet:?xt=urn:btih:' + hash + '&tr=' + encodeURIComponent('wss://tracker.custom.example/announce');
  const result = inspectStream({ url: magnet });
  assert.equal(result.stream.kind, 'torrent');
  assert.ok(result.stream.announce.includes('wss://tracker.custom.example/announce'));
});

test('preserves provider MIME type and format on normalized stream', () => {
  const stream = normalizeStream({ url: 'https://cdn.example/stream.mpd', mimeType: 'application/dash+xml' });
  assert.equal(stream.format, 'DASH');
  assert.equal(stream.mimeType, 'application/dash+xml');
});


test('translates provider metadata labels while preserving media IDs and links', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => ({
    ok: true,
    json: async () => [[['Hello', 'Hola'], [' world', ' mundo']]]
  });
  try {
    const item = await translateMediaItemToEnglish({
      id: 'provider:123',
      name: 'Hola mundo',
      description: 'Una historia',
      poster: 'https://cdn.example/poster.jpg',
      type: 'movie'
    });
    assert.equal(item.id, 'provider:123');
    assert.equal(item.poster, 'https://cdn.example/poster.jpg');
    assert.equal(item.type, 'movie');
    assert.equal(item.name, 'Hello world');
    assert.equal(item.description, 'Hello world');
    const stream = await translateStreamLabelsToEnglish({
      title: 'Hola mundo',
      url: 'https://cdn.example/video.mp4',
      description: 'Una historia'
    });
    assert.equal(stream.url, 'https://cdn.example/video.mp4');
    assert.equal(stream.title, 'Hello world');
  } finally { globalThis.fetch = originalFetch; }
});

test('keeps original metadata when translation service is unavailable', async () => {
  const originalFetch = globalThis.fetch;
  globalThis.fetch = async () => { throw new Error('offline'); };
  try {
    const item = await translateMediaItemToEnglish({ id: 'x', name: 'Bonjour' });
    assert.equal(item.name, 'Bonjour');
    assert.equal(item.id, 'x');
  } finally { globalThis.fetch = originalFetch; }
});
