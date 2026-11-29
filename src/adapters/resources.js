function resourceNames(addon){return (addon.resources||[]).map(r=>typeof r==='string'?r:r?.name).filter(Boolean)}
function endpoint(addon,resource,type,id){if(!resourceNames(addon).includes(resource))throw new Error('Provider does not support '+resource+' resources.');return new URL(resource+'/'+encodeURIComponent(type)+'/'+encodeURIComponent(id)+'.json',addon.baseUrl).href}
async function json(url){const r=await fetch(url,{headers:{Accept:'application/json'}});if(!r.ok)throw new Error('Provider request failed ('+r.status+').');return r.json()}
export async function fetchMeta(addon,type,id){const data=await json(endpoint(addon,'meta',type,id));return data.meta||null}
export async function fetchStreams(addon,type,id){const data=await json(endpoint(addon,'stream',type,id));return Array.isArray(data.streams)?data.streams:[]}
export function normalizeStream(stream){if(!stream||typeof stream.url!=='string')return null;let url;try{url=new URL(stream.url)}catch{return null}if(!['https:','http:'].includes(url.protocol))return null;return{url:url.href,title:stream.title||stream.name||'Provider stream',behaviorHints:stream.behaviorHints||{},description:stream.description||''}}
