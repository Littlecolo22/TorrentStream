function resourceNames(addon){return (addon.resources||[]).map(r=>typeof r==='string'?r:r?.name).filter(Boolean)}
export function supportsResource(addon,resource,type,id){const entry=(addon.resources||[]).find(r=>(typeof r==='string'?r:r?.name)===resource);if(!entry)return false;const allowedTypes=Array.isArray(entry.types)&&entry.types.length?entry.types:addon.types;if(Array.isArray(allowedTypes)&&allowedTypes.length&&!allowedTypes.includes(type))return false;const prefixes=Array.isArray(entry.idPrefixes)&&entry.idPrefixes.length?entry.idPrefixes:(Array.isArray(addon.idPrefixes)?addon.idPrefixes:[]);if(prefixes.length&&(!id||!prefixes.some(prefix=>String(id).startsWith(prefix))))return false;return true}
function endpoint(addon,resource,type,id){if(!supportsResource(addon,resource,type,id))throw new Error('Provider does not support '+resource+' for this media type or ID.');return new URL(resource+'/'+encodeURIComponent(type)+'/'+encodeURIComponent(id)+'.json',addon.baseUrl).href}
async function json(url){const r=await fetch(url,{headers:{Accept:'application/json'}});if(!r.ok)throw new Error('Provider request failed ('+r.status+').');return r.json()}
export async function fetchMeta(addon,type,id){const data=await json(endpoint(addon,'meta',type,id));return data.meta||null}
export async function fetchStreams(addon,type,id){const data=await json(endpoint(addon,'stream',type,id));return Array.isArray(data.streams)?data.streams:[]}

// Browser clients can only announce to WebSocket trackers and connect to WebRTC peers.
// Keep this list to current WebTorrent-compatible trackers; UDP trackers are not browser-accessible.
const DEFAULT_WEBRTC_TRACKERS=['wss://tracker.openwebtorrent.com','wss://tracker.webtorrent.dev'];
function webRtcTracker(value){
  if(typeof value!=='string')return null;
  let tracker=value.trim();
  if(tracker.toLowerCase().startsWith('tracker:'))tracker=tracker.slice(8).trim();
  try{const url=new URL(tracker);return url.protocol==='wss:'?url.href:null}catch{return null}
}
function collectWebRtcTrackers(stream){
  const values=[...(Array.isArray(stream.sources)?stream.sources:[]),...(Array.isArray(stream.announce)?stream.announce:[]),...(Array.isArray(stream.trackers)?stream.trackers:[])];
  const magnet=typeof stream.magnet==='string'?stream.magnet:(typeof stream.url==='string'&&stream.url.startsWith('magnet:')?stream.url:'');
  if(magnet){try{const parsed=new URL(magnet);values.push(...parsed.searchParams.getAll('tr'))}catch{}}
  return Array.from(new Set([...values.map(webRtcTracker),...DEFAULT_WEBRTC_TRACKERS].filter(Boolean)));
}
export function inspectTorrent(stream){
  const hash=String(stream.infoHash||'').trim().toLowerCase();
  if(!/^[a-f0-9]{40}$/.test(hash))return{stream:null,reason:'Torrent info-hash is missing or invalid.'};
  const fileIdx=stream.fileIdx===undefined||stream.fileIdx===null?null:Number(stream.fileIdx);
  if(fileIdx!==null&&(!Number.isInteger(fileIdx)||fileIdx<0))return{stream:null,reason:'Torrent file index is invalid.'};
  const announce=collectWebRtcTrackers(stream);
  return{stream:{kind:'torrent',infoHash:hash,fileIdx,announce,title:stream.title||stream.name||'Public-domain torrent',description:stream.description||'',providerName:''},reason:null};
}
export function inspectStream(stream){
  if(!stream||typeof stream!=='object')return{stream:null,reason:'Provider returned an empty or invalid stream entry.'};
  const rawUrl=typeof stream.url==='string'?stream.url.trim():'';
  if(!rawUrl){
    let hash=stream.infoHash;
    if(!hash&&typeof stream.magnet==='string'){
      try{const magnet=new URL(stream.magnet);const xt=magnet.searchParams.get('xt')||'';hash=xt.match(/urn:btih:([a-f0-9]{40})/i)?.[1]||null}catch{}
    }
    if(hash)return inspectTorrent({...stream,infoHash:hash});
    if(stream.magnet||stream.fileIdx!==undefined)return{stream:null,reason:'Torrent reference is incomplete; a valid 40-character BitTorrent info-hash is required.'};
    if(stream.externalUrl)return{stream:null,reason:'Provider returned an external page, not a direct media URL.'};
    return{stream:null,reason:'No direct media URL was included.'};
  }
  let url;try{url=new URL(rawUrl)}catch{return{stream:null,reason:'Provider returned a malformed media URL.'}}
  if(url.protocol==='magnet:'){
    const xt=url.searchParams.get('xt')||'';
    const hash=xt.match(/urn:btih:([a-f0-9]{40})/i)?.[1];
    return hash?inspectTorrent({...stream,infoHash:hash,magnet:rawUrl}):{stream:null,reason:'Magnet link does not contain a supported 40-character info-hash.'};
  }
  if(!['https:','http:'].includes(url.protocol))return{stream:null,reason:'Unsupported URL scheme: '+url.protocol};
  const mimeType=stream.mimeType||stream.mime_type||stream.behaviorHints?.mimeType||'';
  const path=url.pathname.toLowerCase();
  const format=/\\.m3u8$/.test(path)?'HLS':/\\.mpd$/.test(path)||/dash/i.test(mimeType)?'DASH':/\\.(mp4|m4v)$/.test(path)?'MP4':/\\.webm$/.test(path)?'WebM':mimeType||'Direct URL';
  return{stream:{kind:'direct',url:url.href,title:stream.title||stream.name||'Provider stream',behaviorHints:stream.behaviorHints||{},description:stream.description||'',mimeType,format},reason:null};
}
export function normalizeStream(stream){return inspectStream(stream).stream}
