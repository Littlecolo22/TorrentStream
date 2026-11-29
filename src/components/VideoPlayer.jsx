import React,{useCallback,useEffect,useRef,useState}from'react';
import Hls from'hls.js';
import dashjs from'dashjs';
import{X,ExternalLink,AlertCircle,RefreshCw,LoaderCircle}from'lucide-react';

function mediaError(el){
 const code=el?.error?.code;
 const messages={1:'Playback was cancelled.',2:'The video could not be downloaded. Check the source connection, CORS permissions, or provider availability.',3:'The browser received video data but could not decode it. The file may use an unsupported codec or be damaged.',4:'The browser cannot play this source. It may be a webpage, an unsupported format, or a server that does not return video data.'};
 return messages[code]||'The source did not provide playable video data.';
}
export default function VideoPlayer({stream,onClose}){
 const video=useRef(null);const engine=useRef(null);
 const[error,setError]=useState('');const[status,setStatus]=useState('Preparing video…');const[retry,setRetry]=useState(0);
 const start=useCallback(()=>{
  const el=video.current;if(!el||(!stream?.url&&stream?.kind!=='torrent'))return;
  let hls=null,dash=null,torrentClient=null,disposed=false;
  const clean=()=>{if(hls){hls.destroy();hls=null}if(dash){dash.reset();dash=null}if(torrentClient){const client=torrentClient;torrentClient=null;try{client.destroy()}catch{}}el.pause();el.removeAttribute('src');el.load()};
  engine.current={clean};setError('');setStatus('Connecting to video source…');
  const onLoadStart=()=>setStatus('Connecting to video source…');
  const onWaiting=()=>setStatus('Buffering video…');
  const onStalled=()=>setStatus('The source has stopped sending data. Waiting…');
  const onCanPlay=()=>{setStatus('Ready to play');};
  const onPlaying=()=>setStatus('Playing');
  const onError=()=>{if(!disposed){setError(mediaError(el));setStatus('Playback failed')}}; 
  el.addEventListener('loadstart',onLoadStart);el.addEventListener('waiting',onWaiting);el.addEventListener('stalled',onStalled);el.addEventListener('canplay',onCanPlay);el.addEventListener('playing',onPlaying);el.addEventListener('error',onError);
  const fail=(message)=>{if(!disposed){setError(message);setStatus('Playback failed')}};
  try{
   if(stream.kind==='torrent'){
    setStatus('Starting browser torrent engine…');
    import('webtorrent/dist/webtorrent.min.js').then(({default:WebTorrent})=>{
     if(disposed)return;
     if(!WebTorrent.WEBRTC_SUPPORT){fail('This browser does not support WebRTC torrent peers. Try an updated Chrome, Firefox, or Safari browser.');return}
     const client=new WebTorrent();torrentClient=client;
     client.on('error',err=>fail('Torrent engine error: '+(err?.message||'unknown error')));
     client.add(stream.infoHash,{announce:stream.announce||[]},torrent=>{
      if(disposed)return;
      torrent.on('error',err=>fail('Torrent transfer failed: '+(err?.message||'unknown error')));
      const videoFile=(file)=>/\.(mp4|m4v|webm|ogv|mov|mkv)$/i.test(file.name||'');
      const file=Number.isInteger(stream.fileIdx)&&torrent.files[stream.fileIdx]&&videoFile(torrent.files[stream.fileIdx])?torrent.files[stream.fileIdx]:torrent.files.filter(videoFile).sort((a,b)=>b.length-a.length)[0];
      if(!file){fail('Torrent metadata loaded, but no supported video file was found.');return}
      setStatus('Found '+file.name+'. Connecting to WebRTC peers…');
      try{file.streamTo(el);setStatus('Torrent stream ready. Press Play to begin.')}catch(err){fail('Could not attach torrent video: '+(err?.message||'unknown error'))}
     });
    }).catch(err=>fail('Could not load the torrent playback engine: '+(err?.message||'check the app build and network connection.')));
    return;
   }
   const url=stream.url;const path=new URL(url).pathname.toLowerCase();const mime=String(stream.mimeType||'').toLowerCase();
   const isHls=path.endsWith('.m3u8')||mime.includes('mpegurl')||mime.includes('m3u');
   const isDash=path.endsWith('.mpd')||mime.includes('dash');
   if(isHls){
    if(Hls.isSupported()){
     hls=new Hls({enableWorker:true,lowLatencyMode:false,backBufferLength:30,maxBufferLength:20,maxMaxBufferLength:40,maxBufferSize:60*1000*1000,manifestLoadingTimeOut:12000,levelLoadingTimeOut:12000});
     hls.on(Hls.Events.MANIFEST_PARSED,()=>{if(!disposed)setStatus('Stream loaded. Press Play if playback does not start.')});
     hls.on(Hls.Events.ERROR,(_,data)=>{if(!data.fatal)return;const reason=data.details||data.type||'unknown HLS error';if(data.type===Hls.ErrorTypes.NETWORK_ERROR){fail('HLS network error ('+reason+'). The host may be offline or block browser CORS requests.')}else if(data.type===Hls.ErrorTypes.MEDIA_ERROR){setStatus('Recovering from a media decoding error…');hls.recoverMediaError()}else fail('HLS playback error ('+reason+'). The stream may use an unsupported codec.')});
     hls.loadSource(url);hls.attachMedia(el);
    }else if(el.canPlayType('application/vnd.apple.mpegurl')){el.src=url;el.load()}
    else fail('This browser does not support HLS playback.');
   }else if(isDash){
    if(dashjs.supportsMediaSource()){dash=dashjs.MediaPlayer().create();dash.updateSettings({streaming:{lowLatencyEnabled:false,buffer:{stableBufferTime:8,bufferTimeAtTopQuality:12}}});dash.on(dashjs.MediaPlayer.events.ERROR,e=>{const detail=e?.error?.message||e?.event?.message||'DASH source error';fail('DASH playback failed: '+detail)});dash.on(dashjs.MediaPlayer.events.STREAM_INITIALIZED,()=>{if(!disposed)setStatus('Stream loaded. Press Play if needed.')});dash.initialize(el,url,false)}
    else fail('This browser does not support MPEG-DASH playback.');
   }else{el.src=url;el.load();setStatus('Loading video file…')}
  }catch(e){fail(e?.message||'The player could not open this source.')}
  return()=>{disposed=true;el.removeEventListener('loadstart',onLoadStart);el.removeEventListener('waiting',onWaiting);el.removeEventListener('stalled',onStalled);el.removeEventListener('canplay',onCanPlay);el.removeEventListener('playing',onPlaying);el.removeEventListener('error',onError);clean();if(engine.current?.clean===clean)engine.current=null};
 },[stream,retry]);
 useEffect(()=>{const cleanup=start();return cleanup},[start]);
 const retryPlayback=()=>{if(engine.current?.clean)engine.current.clean();setRetry(x=>x+1)};
 const playNow=()=>{const el=video.current;if(el)el.play().then(()=>setError('')).catch(e=>setError(e?.name==='NotAllowedError'?'Tap the video Play control to begin playback.':e?.message||'Playback could not start.'))};
 const playWithExo=()=>{if(!stream?.url){setError('ExoPlayer needs a direct HTTPS video URL. Torrent peer streams cannot be handed off yet.');return}if(window.TorrentStreamAndroid?.playWithExoPlayer){window.TorrentStreamAndroid.playWithExoPlayer(stream.url,stream.title||'Now playing')}else setError('ExoPlayer is available in the native Android app build, not in the website browser.')};
 const playExternal=()=>{if(!stream?.url){setError('External players need a direct HTTPS video URL. Torrent peer streams cannot be handed off.');return}if(window.TorrentStreamAndroid?.openExternalPlayer){window.TorrentStreamAndroid.openExternalPlayer(stream.url)}else window.open(stream.url,'_blank','noopener,noreferrer')};
 return <div className="player-backdrop" onMouseDown={e=>{if(e.target===e.currentTarget)onClose()}}><section className="player-dialog" role="dialog" aria-modal="true" aria-label="Video player"><div className="player-head"><div><b>{stream?.title||'Now playing'}</b><small>{stream?.providerName||stream?.format||'Video source'} · {stream?.format||'Direct media'}</small></div><button className="icon-btn" onClick={onClose} aria-label="Close player"><X/></button></div><div className="video-stage"><video ref={video} controls playsInline preload="metadata" onDoubleClick={e=>{const el=e.currentTarget;if(el.requestFullscreen)el.requestFullscreen()}}/><div className="video-status">{error?<><AlertCircle size={16}/><span>{error}</span></>:<><LoaderCircle size={15} className={status==='Playing'||status==='Ready to play'?'':'spin'}/><span>{status}</span></>}</div></div><div className="player-foot"><button className="secondary" onClick={retryPlayback}><RefreshCw size={14}/> Retry playback</button><button className="primary" onClick={playNow}><PlayIcon/> Play</button>{stream?.url&&<><button className="secondary" onClick={playWithExo}>ExoPlayer</button><button className="secondary" onClick={playExternal}>External player</button></>} {stream?.url&&<a href={stream.url} target="_blank" rel="noopener noreferrer">Open source <ExternalLink size={13}/></a>}</div><p className="player-help">If the source is a webpage rather than a video stream, or its server blocks browser playback, it cannot be played inside this video window. Some video codecs are also unsupported by mobile browsers.</p></section></div>
}
function PlayIcon(){return <span aria-hidden="true">▶</span>}
