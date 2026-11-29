import React,{useEffect,useRef,useState}from'react';import Hls from'hls.js';import dashjs from'dashjs';import WebTorrent from'webtorrent';import{X,ExternalLink,AlertCircle}from'lucide-react';
export default function VideoPlayer({stream,onClose}){const video=useRef(null);const[error,setError]=useState('');const[status,setStatus]=useState('');useEffect(()=>{const el=video.current;if(!el||!stream)return;let hls;let dash;let client;let cancelled=false;setError('');setStatus('');
if(stream.kind==='torrent'){
 if(!WebTorrent.WEBRTC_SUPPORT){setError('This browser does not support WebRTC torrent playback. Try an updated Chrome or Firefox browser.');return}
 setStatus('Connecting to WebRTC peers…');
 try{
  client=new WebTorrent();
  client.on('error',err=>{if(!cancelled)setError(err?.message||'Torrent client error.')});
  const magnet='magnet:?xt=urn:btih:'+stream.infoHash+stream.announce.map(t=>'&tr='+encodeURIComponent(t)).join('');
  client.add(magnet,torrent=>{
   if(cancelled)return;
   const videoFiles=torrent.files.filter(file=>/\.(mp4|m4v|webm|ogv|mov|mkv)$/i.test(file.name));
   const file=stream.fileIdx!==null?torrent.files[stream.fileIdx]:videoFiles[0];
   if(!file){setError('The selected torrent file was not found or is not a supported video.');return}
   if(!/\.(mp4|m4v|webm|ogv|mov|mkv)$/i.test(file.name)){setError('The selected torrent item is not a recognized video file.');return}
   setStatus('Found '+file.name+'. Waiting for WebRTC peers and video data…');
   torrent.on('download',()=>{if(!cancelled)setStatus('Downloading '+file.name+' · '+(torrent.progress*100).toFixed(1)+'%')});
   torrent.on('wire',()=>{if(!cancelled)setStatus('Connected to a peer · '+file.name)});
   file.streamTo(el);
   el.play().catch(()=>setStatus('Video is ready. Press Play to start.'));
  });
 }catch(err){setError(err?.message||'Could not start browser torrent playback.')}
 return()=>{cancelled=true;if(client)client.destroy(err=>{});el.removeAttribute('src');el.load()};
}
const url=stream.url;if(!url)return;const path=new URL(url).pathname.toLowerCase();const mime=(stream.mimeType||'').toLowerCase();if((path.endsWith('.mpd')||mime.includes('dash'))&&dashjs.supportsMediaSource()){dash=dashjs.MediaPlayer().create();dash.initialize(el,url,true);dash.on(dashjs.MediaPlayer.events.ERROR,()=>setError('DASH playback failed. The source may be unavailable or may block browser access.'));}else if((path.endsWith('.m3u8')||mime.includes('mpegurl'))&&Hls.isSupported()){hls=new Hls({enableWorker:true});hls.loadSource(url);hls.attachMedia(el);hls.on(Hls.Events.ERROR,(_,data)=>{if(data.fatal)setError('HLS playback failed. The source may be unavailable or may block browser access.')});}else if(el.canPlayType('application/vnd.apple.mpegurl')&&(path.endsWith('.m3u8')||mime.includes('mpegurl')))el.src=url;else el.src=url;return()=>{if(hls)hls.destroy();if(dash)dash.reset();el.removeAttribute('src');el.load()};},[stream]);return <div className="player-backdrop" onMouseDown={e=>{if(e.target===e.currentTarget)onClose()}}><section className="player-dialog"><div className="player-head"><div><b>{stream?.title||'Now playing'}</b><small>{stream?.kind==='torrent'?'Public-domain torrent · WebRTC peer playback':'Playback from your selected provider'}</small></div><button className="icon-btn" onClick={onClose}><X/></button></div><video ref={video} controls autoPlay playsInline/><div className="player-foot">{status&&<span>{status}</span>}{error&&<span className="player-error"><AlertCircle size={15}/>{error}</span>}{stream?.url&&<a href={stream.url} target="_blank" rel="noreferrer">Open source <ExternalLink size={13}/></a>}</div></section></div>}
