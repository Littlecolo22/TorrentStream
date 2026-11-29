const cache = new Map();
const CACHE_PREFIX = 'ts-translation-en:';
const MAX_CACHE_ENTRIES = 500;

function readCache(key) {
  if (cache.has(key)) return cache.get(key);
  try {
    const value = localStorage.getItem(CACHE_PREFIX + key);
    if (value) {
      const parsed = JSON.parse(value);
      cache.set(key, parsed);
      return parsed;
    }
  } catch {}
  return null;
}

function writeCache(key, value) {
  cache.set(key, value);
  try {
    const keys = [];
    for (let i = 0; i < localStorage.length; i++) {
      const name = localStorage.key(i);
      if (name?.startsWith(CACHE_PREFIX)) keys.push(name);
    }
    if (keys.length >= MAX_CACHE_ENTRIES) localStorage.removeItem(keys[0]);
    localStorage.setItem(CACHE_PREFIX + key, JSON.stringify(value));
  } catch {}
}

export async function translateTextToEnglish(value) {
  if (typeof value !== 'string' || !value.trim()) return value;
  const text = value.trim();
  if (text.length > 4500) return value;
  const key = text;
  const cached = readCache(key);
  if (cached !== null) return cached;

  try {
    const endpoint = new URL('https://translate.googleapis.com/translate_a/single');
    endpoint.searchParams.set('client', 'gtx');
    endpoint.searchParams.set('sl', 'auto');
    endpoint.searchParams.set('tl', 'en');
    endpoint.searchParams.set('dt', 't');
    endpoint.searchParams.set('q', text);
    const response = await fetch(endpoint.href, { headers: { Accept: 'application/json' } });
    if (!response.ok) return value;
    const data = await response.json();
    const translated = Array.isArray(data?.[0])
      ? data[0].map(part => Array.isArray(part) ? part[0] : '').join('').trim()
      : '';
    if (!translated) return value;
    writeCache(key, translated);
    return translated;
  } catch {
    // Translation is best-effort: provider metadata and playback must remain available.
    return value;
  }
}

const TEXT_FIELDS = ['name', 'title', 'description', 'overview', 'releaseInfo', 'runtime'];
export async function translateMediaItemToEnglish(item) {
  if (!item || typeof item !== 'object' || Array.isArray(item)) return item;
  const translated = { ...item };
  await Promise.all(TEXT_FIELDS.map(async field => {
    if (typeof translated[field] === 'string') {
      translated[field] = await translateTextToEnglish(translated[field]);
    }
  }));
  if (Array.isArray(translated.genres)) {
    translated.genres = await Promise.all(translated.genres.map(translateTextToEnglish));
  }
  if (Array.isArray(translated.videos)) {
    translated.videos = await Promise.all(translated.videos.map(async episode => {
      const result = { ...episode };
      for (const field of ['title', 'overview']) {
        if (typeof result[field] === 'string') result[field] = await translateTextToEnglish(result[field]);
      }
      return result;
    }));
  }
  return translated;
}

export async function translateMediaItemsToEnglish(items, limit = 60) {
  if (!Array.isArray(items)) return items;
  const translated = items.slice();
  const count = Math.min(items.length, limit);
  let cursor = 0;
  const workers = Array.from({ length: Math.min(3, count) }, async () => {
    while (cursor < count) {
      const index = cursor++;
      translated[index] = await translateMediaItemToEnglish(items[index]);
    }
  });
  await Promise.all(workers);
  return translated;
}

export async function translateStreamLabelsToEnglish(stream) {
  if (!stream || typeof stream !== 'object') return stream;
  const result = { ...stream };
  for (const field of ['title', 'name', 'description']) {
    if (typeof result[field] === 'string') result[field] = await translateTextToEnglish(result[field]);
  }
  return result;
}
