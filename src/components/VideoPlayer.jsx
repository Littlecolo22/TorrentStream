import React,{useCallback,useEffect,useRef,useState}from'react';
import Hls from'hls.js';
import dashjs from'dashjs';
import{X,ExternalLink,AlertCircle,RefreshCw,LoaderCircle,Users,ArrowDownToLine,ArrowUpFromLine,HardDrive,Wifi}from'lucide-react';

function mediaError(el){
 const code=el?.error?.code;
 const messages={1:'Playback was cancelled.',2:'The video could not be downloaded. Check the source connection, CORS permissions, or provider availability.',3:'The browser received video data but could not decode it. The file may use an unsupported codec or be damaged.',4:'The browser cannot play this source. It may be a webpage, an unsupported format, or a server that does not return video data.'};
 return messages[code]||'The source did not provide playable video data.';
}
function bytes(value){const n=Number(value)||0;if(n<1024)return n+' B';if(n<1024*1024)return(n/1024).toFixed(1)+' KB';if(n<1024**3)return(n/1024**2).toFixed(1)+' MB';return(n/1024**3).toFixed(2)+' GB'}
function speed(value){return bytes(value)+'/s'}
export default function VideoPlayer({stream,onClose}){
 const video=useRef(null);const engine=useRef(null);
 const[error,setError]=useState('');const[status,setStatus]=useState('Preparing video…');const[retry,setRetry]=useState(0);
 const[torrentStats,setTorrentStats]=useState(null);
 const start=useCallback(()=>{
  const el=video.current;if(!el||(!stream?.url&&stream?.kind!=='torrent'))return;
  let hls=null,dash=null,torrentClient=null,disposed=false,poll=null;
  const clean=()=>{if(disposed)return;disposed=true;if(poll)clearInterval(poll);if(hls){hls.destroy();hls=null}if(dash){dash.reset();dash=null}if(torrentClient){const client=torrentClient;torrentClient=null;try{client.destroy()}catch{}}el.pause();el.removeAttribute('src');el.load()};
  engine.current={clean};setError('');setTorrentStats(null);setStatus('Connecting to video source…');
  const onLoadStart=()=>setStatus('Connecting to video source…');
  const onWaiting=()=>setStatus('Buffering video…');
  const onStalled=()=>setStatus('The source has stopped sending data. Waiting for more video data…');
  const onCanPlay=()=>setStatus('Video data received · Ready to play');
  const onPlaying=()=>setStatus('Playing');
  const onError=()=>{if(!disposed){setError(mediaError(el));setStatus('Playback failed')}};
  el.addEventListener('loadstart',onLoadStart);el.addEventListener('waiting',onWaiting);el.addEventListener('stalled',onStalled);el.addEventListener('canplay',onCanPlay);el.addEventListener('playing',onPlaying);el.addEventListener('error',onError);
  const fail=(message)=>{if(!disposed){if(poll){clearInterval(poll);poll=null}setError(message);setStatus('Playback failed')}};
  try{
   if(stream.kind==='torrent'){
    const bridge=window.TorrentStreamAndroid;
    if(bridge?.startNativeTorrentDownload&&bridge?.nativeTorrentStatus&&bridge?.playSavedDownload){
     const magnet='magnet:?xt=urn:btih:'+encodeURIComponent(stream.infoHash)+(stream.announce||[]).map(tr=>'&tr='+encodeURIComponent(tr)).join('');
     if(!bridge.startNativeTorrentDownload(magnet,stream.title||'Now playing')){
      let reason='Native torrent engine could not start.';try{reason=JSON.parse(bridge.nativeTorrentStatus()).error||reason}catch{}fail(reason);
     }else{
      setStatus('Native torrent engine · Finding TCP/UDP peers…');
      let nativePlayerOpened=false;
      const refreshNative=()=>{
       if(disposed||nativePlayerOpened)return;
       try{
        const native=JSON.parse(bridge.nativeTorrentStatus()||'{}');
        const progress=Math.max(0,Math.min(100,Number(native.progress)||0));
        setTorrentStats({native:true,peers:native.peers||0,downloaded:native.downloaded||0,uploaded:0,downloadSpeed:native.downloadRate||0,uploadSpeed:0,length:native.total||0,progress,done:native.phase==='complete'});
        if(native.phase==='error'){fail(native.error||'Native torrent download failed.')}
        else if(native.phase==='downloading'&&bridge.playNativeTorrent){
         const opened=bridge.playNativeTorrent(native.fileName||stream.title||'Now playing');
         if(opened){
          nativePlayerOpened=true;
          if(poll){clearInterval(poll);poll=null}
          setStatus('Opening progressive native torrent playback…');
          onClose();
         }else setStatus('Torrent metadata ready · Preparing video file…');
        }else if(native.phase==='complete'){
         if(poll){clearInterval(poll);poll=null}
         setStatus('Video downloaded and verified · Opening native player…');
         bridge.playSavedDownload(native.storedName,native.fileName||stream.title||'Now playing');
         onClose();
        }else setStatus('Native torrent · '+(native.peers||0)+' peer(s) · '+(native.phase==='metadata'?'Loading torrent metadata':'Connecting to peers'));
       }catch(err){fail(err?.message||'Could not read native torrent status.')}
      };
      poll=setInterval(refreshNative,1000);refreshNative();
     }
    }else{
     setStatus('Loading browser torrent engine…');
     import('webtorrent/dist/webtorrent.min.js').then(({default:WebTorrent})=>{
      if(disposed)return;
      if(!WebTorrent.WEBRTC_SUPPORT){fail('This browser does not support WebRTC torrent peers. Standard TCP/UDP peers require the native Android app.');return}
      setStatus('Torrent engine ready · Finding WebRTC peers…');
      const client=new WebTorrent();torrentClient=client;
      client.on('error',err=>fail('Torrent engine error: '+(err?.message||'unknown error')));
      client.add(stream.infoHash,{announce:stream.announce||[],noPeersIntervalTime:15},torrent=>{
       if(disposed)return;
       torrent.on('error',err=>fail('Torrent transfer failed: '+(err?.message||'unknown error')));
       torrent.on('noPeers',announceType=>{if(!disposed&&(torrent.numPeers||0)===0)setStatus(announceType==='tracker'?'No WebRTC peers found on the trackers yet. This torrent may only have ordinary TCP/UDP peers.':'No browser-compatible peers found yet. Waiting for WebRTC peers…')});
       torrent.on('warning',err=>{if(!disposed&&err?.message)setStatus('Torrent tracker warning: '+err.message)});
       const videoFile=file=>/\.(mp4|m4v|webm|ogv|mov|mkv)$/i.test(file.name||'');
       const file=Number.isInteger(stream.fileIdx)&&torrent.files[stream.fileIdx]&&videoFile(torrent.files[stream.fileIdx])?torrent.files[stream.fileIdx]:torrent.files.filter(videoFile).sort((a,b)=>b.length-a.length)[0];
       if(!file){fail('Torrent metadata loaded, but no supported video file was found.');return}
       const refresh=()=>{if(disposed)return;setTorrentStats({peers:torrent.numPeers||0,downloaded:torrent.downloaded||0,uploaded:torrent.uploaded||0,downloadSpeed:torrent.downloadSpeed||0,uploadSpeed:torrent.uploadSpeed||0,length:file.length||torrent.length||0,progress:Math.max(0,Math.min(100,Math.round((torrent.progress||0)*100))),done:!!torrent.done});};
       refresh();poll=setInterval(refresh,1000);
       torrent.on('wire',refresh);torrent.on('download',refresh);torrent.on('upload',refresh);torrent.on('done',()=>{refresh();setStatus('Torrent fully downloaded · Seeding available while connected')});
       setStatus('Torrent metadata loaded · Waiting for video pieces…');
       try{file.streamTo(el);setStatus('Receiving video pieces · Tap Play to watch');el.play().then(()=>{if(!disposed)setStatus('Playing · Torrent downloading in background')}).catch(()=>{if(!disposed)setStatus('Video source connected · Tap the video Play control')})}catch(err){fail('Could not attach torrent video: '+(err?.message||'unknown error'))}
      });
     }).catch(err=>fail('Could not load the torrent playback engine: '+(err?.message||'check the app build and network connection.')));
    }
   }else{
    const url=stream.url;const path=new URL(url).pathname.toLowerCase();const mime=String(stream.mimeType||'').toLowerCase();
    const isHls=path.endsWith('.m3u8')||mime.includes('mpegurl')||mime.includes('m3u');
    const isDash=path.endsWith('.mpd')||mime.includes('dash');
    if(isHls){
     if(Hls.isSupported()){hls=new Hls({enableWorker:true,lowLatencyMode:false,capLevelToPlayerSize:true,startLevel:-1,backBufferLength:30,maxBufferLength:30,maxMaxBufferLength:60,maxBufferSize:80*1000*1000,manifestLoadingTimeOut:12000,levelLoadingTimeOut:12000});hls.on(Hls.Events.MANIFEST_PARSED,()=>{if(!disposed)setStatus('Stream loaded · Tap Play if needed')});hls.on(Hls.Events.ERROR,(_,data)=>{if(!data.fatal)return;const reason=data.details||data.type||'unknown HLS error';if(data.type===Hls.ErrorTypes.NETWORK_ERROR)fail('HLS network error ('+reason+'). The host may be offline or block browser CORS requests.');else if(data.type===Hls.ErrorTypes.MEDIA_ERROR){setStatus('Recovering from a media decoding error…');hls.recoverMediaError()}else fail('HLS playback error ('+reason+'). The stream may use an unsupported codec.')});hls.loadSource(url);hls.attachMedia(el)}
     else if(el.canPlayType('application/vnd.apple.mpegurl')){el.src=url;el.load()}else fail('This browser does not support HLS playback.');
    }else if(isDash){if(dashjs.supportsMediaSource()){dash=dashjs.MediaPlayer().create();dash.updateSettings({streaming:{lowLatencyEnabled:false,buffer:{stableBufferTime:10,bufferTimeAtTopQuality:15,bufferToKeep:20}}});dash.on(dashjs.MediaPlayer.events.ERROR,e=>fail('DASH playback failed: '+(e?.error?.message||e?.event?.message||'DASH source error')));dash.on(dashjs.MediaPlayer.events.STREAM_INITIALIZED,()=>{if(!disposed)setStatus('Stream loaded · Tap Play if needed')});dash.initialize(el,url,false)}else fail('This browser does not support MPEG-DASH playback.')}
    else{el.src=url;el.load();setStatus('Loading video file…')}
   }
  }catch(e){fail(e?.message||'The player could not open this source.')}
  return()=>{clean();el.removeEventListener('loadstart',onLoadStart);el.removeEventListener('waiting',onWaiting);el.removeEventListener('stalled',onStalled);el.removeEventListener('canplay',onCanPlay);el.removeEventListener('playing',onPlaying);el.removeEventListener('error',onError);if(engine.current?.clean===clean)engine.current=null};
 },[stream,retry,onClose]);
 useEffect(()=>{const cleanup=start();return cleanup},[start]);
 const retryPlayback=()=>{if(engine.current?.clean)engine.current.clean();setRetry(x=>x+1)};
 const playNow=()=>{if(stream?.kind==='torrent'&&window.TorrentStreamAndroid?.startNativeTorrentDownload){setStatus('Native torrent download is running. The Android player opens when the video is complete.');return}const el=video.current;if(el)el.play().then(()=>setError('')).catch(e=>setError(e?.name==='NotAllowedError'?'Tap the video Play control to begin playback.':e?.message||'Playback could not start.'))};
 const playWithExo=()=>{if(!stream?.url){setError('ExoPlayer needs a direct HTTPS video URL. Torrent peer streams cannot be handed off yet.');return}if(window.TorrentStreamAndroid?.playWithExoPlayer)window.TorrentStreamAndroid.playWithExoPlayer(stream.url,stream.title||'Now playing');else setError('ExoPlayer is available in the native Android app build, not in the website browser.')};
 const playExternal=()=>{if(!stream?.url){setError('External players need a direct HTTPS video URL. Torrent peer streams cannot be handed off.');return}if(window.TorrentStreamAndroid?.openExternalPlayer)window.TorrentStreamAndroid.openExternalPlayer(stream.url);else window.open(stream.url,'_blank','noopener,noreferrer')};
 return <div className="player-backdrop" onMouseDown={e=>{if(e.target===e.currentTarget)onClose()}}><section className="player-dialog" role="dialog" aria-modal="true" aria-label="Video player"><div className="player-head"><div><b>{stream?.title||'Now playing'}</b><small>{stream?.providerName||stream?.format||'Video source'} · {stream?.format||'Direct media'}</small></div><button className="icon-btn" onClick={onClose} aria-label="Close player"><X/></button></div><div className="video-stage"><video ref={video} controls playsInline preload="metadata" onDoubleClick={e=>{const el=e.currentTarget;if(el.requestFullscreen)el.requestFullscreen()}}/><div className="video-status">{error?<><AlertCircle size={16}/><span>{error}</span></>:<><LoaderCircle size={15} className={status==='Playing'||status==='Ready to play'?'':'spin'}/><span>{status}</span></>}</div></div>{stream?.kind==='torrent'&&<div className="torrent-status"><div className="torrent-status-heading"><b><Wifi size={14}/> Torrent connection</b><span>{torrentStats?.done?'Complete':torrentStats?'Receiving':'Connecting'}</span></div><div className="torrent-progress"><i style={{width:(torrentStats?.progress||0)+'%'}}/></div><div className="torrent-stats"><span><Users size={13}/> Peers <b>{torrentStats?.peers??'—'}</b></span><span><ArrowDownToLine size={13}/> Download <b>{speed(torrentStats?.downloadSpeed)}</b></span><span><ArrowUpFromLine size={13}/> Upload <b>{speed(torrentStats?.uploadSpeed)}</b></span><span><HardDrive size={13}/> Received <b>{bytes(torrentStats?.downloaded)}</b></span><span><HardDrive size={13}/> Total <b>{bytes(torrentStats?.length)}</b></span></div><small className="torrent-note">{torrentStats?.native?(torrentStats?.done?'The selected video is verified and ready in the native player.':'Android native engine is downloading the selected video from regular BitTorrent peers. Playback starts when the file is complete.'):torrentStats?.done?'All torrent pieces downloaded. Uploading to other peers is seeding.':torrentStats?.peers?'Receiving pieces from WebRTC peers. Upload speed shows whether this device is sharing pieces back.':'Waiting for browser-compatible WebRTC peers.'}</small></div>}<div className="player-foot"><button className="secondary" onClick={retryPlayback}><RefreshCw size={14}/> Retry playback</button><button className="primary" onClick={playNow}><span aria-hidden="true">▶</span> Play</button>{stream?.url&&<><button className="secondary" onClick={playWithExo}>ExoPlayer</button><button className="secondary" onClick={playExternal}>External player</button></>}{stream?.url&&<a href={stream.url} target="_blank" rel="noopener noreferrer">Open source <ExternalLink size={13}/></a>}</div><p className="player-help">{stream?.kind==='torrent'?(window.TorrentStreamAndroid?.startNativeTorrentDownload?'The Android app uses its native BitTorrent engine for TCP/UDP peers. It downloads and verifies the selected video before opening ExoPlayer.':'Browser torrent playback requires WebRTC-capable peers; conventional TCP/UDP peers require the Android app.'):'If the source is a webpage rather than a video stream, or its server blocks browser playback, it cannot be played inside this video window. Some video codecs are also unsupported by mobile browsers.'}</p></section></div>
}
