import Scopes from './Scopes';
import { useEffect, useRef, useState } from 'react';
import { cropBox, fitFrame } from './geometry';
import { previewConnection, startFeed } from './feed';
import './preview.css';

const labels = {
  waiting:'Waiting for a frame…', busy:'Camera busy', unsupported:'Preview unavailable for this camera',
  disconnected:'Camera disconnected', stale:'Waiting for a new frame…', auth:'Sign in to resume preview',
  stopped:'Preview stopped',
};

function Guides({ width, height, settings }) {
  const crop = cropBox(width,height,settings.aspect);
  const safe = settings.safe / 100;
  const cuts = settings.grid === 'Thirds' ? [1/3,2/3] : settings.grid === 'Center' ? [0.5] : [];
  return <svg className="preview-guides" viewBox={`0 0 ${width} ${height}`} aria-hidden="true">
    {settings.aspect !== 'Native' && <>
      <path fillRule="evenodd" fill="rgba(0,0,0,.62)" d={`M0 0h${width}v${height}H0z M${crop.x} ${crop.y}h${crop.width}v${crop.height}H${crop.x}z`}/>
      <rect x={crop.x} y={crop.y} width={crop.width} height={crop.height}/>
    </>}
    <svg x={crop.x} y={crop.y} width={crop.width} height={crop.height}>
      {cuts.map(n => <g key={n}><line x1={n*100+'%'} x2={n*100+'%'} y1="0" y2="100%"/>
        <line x1="0" x2="100%" y1={n*100+'%'} y2={n*100+'%'}/></g>)}
      {settings.portrait && <line className="preview-eye" x1="0" x2="100%" y1="33.333%" y2="33.333%"/>}
      {safe > 0 && <rect x={safe*100+'%'} y={safe*100+'%'} width={(1-2*safe)*100+'%'} height={(1-2*safe)*100+'%'} strokeDasharray="5 4"/>}
    </svg>
  </svg>;
}

export default function PreviewStage({ id, session, enabled=true, guides, reference, mode='Off', limit=245, profile, warning, onDenied }) {
  const outer = useRef(null), image = useRef(null);
  const [space,setSpace] = useState({width:0,height:0});
  const [stats,setStats] = useState({state:'waiting',width:0,height:0,fps:null});
  const [visible,setVisible] = useState(() => !document.hidden);
  useEffect(() => {
    const change = () => setVisible(!document.hidden);
    document.addEventListener('visibilitychange',change);
    return () => document.removeEventListener('visibilitychange',change);
  },[]);
  useEffect(() => {
    const observer = new ResizeObserver(entries => {
      const {width,height} = entries[0].contentRect;
      setSpace({width,height});
    });
    observer.observe(outer.current);
    return () => observer.disconnect();
  },[]);
  useEffect(() => {
    if (!enabled || !visible) return;
    return startFeed({ ...previewConnection(id,session), image:image.current, update:next => {
      setStats(next);
      if (next.state === 'auth') onDenied?.();
    }});
  },[id,session,enabled,visible,onDenied]);
  const state = enabled && visible ? stats.state : 'stopped';
  const size = fitFrame(space.width,space.height,stats.width,stats.height);
  return <div className={guides ? 'preview-stage guided-stage' : 'preview-stage clean-stage'} ref={outer}>
    <div className="preview-pixels" style={size} hidden={state !== 'live'}>
      <img ref={image} alt={`Live camera ${id}`} className="preview-image" />
      {guides && mode !== 'Off' && state === 'live' && <Scopes profile={profile} warning={warning} image={image} stats={stats} mode={mode} limit={limit}/>}
      {reference && <img className="preview-reference" alt="" src={reference} style={{opacity:guides.opacity/100}}/>}
      {guides && stats.width > 0 && <Guides width={stats.width} height={stats.height} settings={guides}/>}
    </div>
    {guides && state === 'live' && <button className="save-calibration-frame" type="button" onClick={() => {
      const current = image.current;
      if (!current?.complete || !current.naturalWidth || !current.src.startsWith('blob:')) return;
      const link = document.createElement('a');
      link.href = current.src;
      link.download = 'live-' + Date.now();
      link.click();
    }}>Save clean frame</button>}
    {state !== 'live' && <span role="status" className="preview-message">{labels[state]}</span>}
    {guides && state === 'live' && <output className="preview-metrics">{stats.width} × {stats.height} · {stats.fps === null ? 'Measuring…' : stats.fps.toFixed(1) + ' delivered frames/s'}</output>}
  </div>;
}
