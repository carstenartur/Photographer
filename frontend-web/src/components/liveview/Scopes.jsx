import { useEffect, useRef, useState } from 'react';
import { ettr, rawZebra } from './rawProfile';
import { analyse } from './scopes';

export default function Scopes({ image, stats, mode, limit, profile, warning }) {
  const overlay = useRef(null), graph = useRef(null);
  const [summary,setSummary] = useState('');
  useEffect(() => {
    const source = image.current, canvas = overlay.current;
    if (!source?.naturalWidth || !source.naturalHeight) return;
    const scale = Math.min(1,640/Math.max(source.naturalWidth,source.naturalHeight));
    const w = canvas.width = Math.max(1,Math.round(source.naturalWidth*scale));
    const h = canvas.height = Math.max(1,Math.round(source.naturalHeight*scale));
    try {
      const ctx = canvas.getContext('2d',{willReadFrequently:true});
      ctx.drawImage(source,0,0,w,h);
      const frame = ctx.getImageData(0,0,w,h);
      if (mode === 'RAW zebra') {
        const advice = ettr(frame.data,profile,warning/100);
        const fraction = rawZebra(frame,profile.curves,warning/100);
        ctx.putImageData(frame,0,0);
        setSummary('Estimated RAW ≥ '+warning+'% · '+(100*fraction).toFixed(1)+'% of preview · '+advice);
        return;
      }
      const {bins,luma,highlights,shadows} = analyse(frame.data,w,mode,limit);
      ctx.putImageData(frame,0,0);
      if (graph.current) {
        const scope = graph.current.getContext('2d');
        scope.clearRect(0,0,256,128);
        if (mode === 'RGB histogram') {
          const max = Math.max(...bins.map(channel => Math.max(...channel)));
          scope.globalCompositeOperation = 'lighter';
          bins.forEach((channel,k) => {
            scope.fillStyle = ['#ff0000','#00ff00','#007aff'][k];
            channel.forEach((count,x) => scope.fillRect(x,128,1,-127*Math.sqrt(count/max)));
          });
        } else {
          scope.fillStyle = 'rgba(125,255,200,.22)';
          luma.forEach((v,i) => scope.fillRect(Math.floor((i%w)*256/w),127-(v>>1),1,1));
        }
      }
      const percent = n => (100*n/luma.length).toFixed(1)+'%';
      setSummary('RGB ≥ '+limit+' · '+percent(highlights)+'   Luma ≤ 5 · '+percent(shadows));
    } catch {
      canvas.width = 0;
      if (graph.current) graph.current.width = 256;
      setSummary('Preview analysis unavailable');
    }
  },[image,stats,mode,limit,profile,warning]);
  return <>
    <canvas className="preview-image" ref={overlay}/>
    {['RGB histogram','Waveform'].includes(mode) && <canvas ref={graph} width="256" height="128"
      aria-label={mode} style={{position:'absolute',bottom:0,left:0,width:'36%',background:'#080a0ce0'}}/>}
    <span style={{position:'absolute',left:0,top:0,padding:4,background:'#080a0cd0',fontSize:12}}>{summary}</span>
  </>;
}
