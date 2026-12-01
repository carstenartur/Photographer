import { useEffect, useRef, useState } from 'react';
import { rawFrameSource, rawFrameCatalog, rawFramePreview, rawFrameExport } from '../api/rawFrameApi';
import './RawFrameBrowser.css';

const PAGE = 5;
const FORMATS = {
  TIFF: ['Native sensor TIFF (16-bit)', 'tif'],
  CRX: ['Encoded sensor payload (.crx)', 'crx'],
  DNG: ['Calibrated sensor DNG', 'dng'],
  PNG: ['Developed PNG', 'png'],
  JPEG: ['Developed JPEG', 'jpg'],
};

function Preview({ source, track, index, size, thumbnail = false }) {
  const [result, setResult] = useState(null);
  useEffect(() => {
    const controller = new AbortController();
    let url;
    rawFramePreview(source, track, index, size, controller.signal).then(blob => {
      if (controller.signal.aborted) return;
      url = URL.createObjectURL(blob);
      setResult({ url });
    }).catch(error => {
      if (!controller.signal.aborted) setResult({ error: error.message });
    });
    return () => { controller.abort(); if (url) URL.revokeObjectURL(url); };
  }, [source, track, index, size]);
  if (result?.error) return thumbnail ? <span>Unavailable</span> : <p role="alert">{result.error}</p>;
  if (!result) return <span aria-live={thumbnail ? 'off' : 'polite'}>{thumbnail ? '…' : 'Developing preview…'}</span>;
  return <img src={result.url} alt={thumbnail ? '' : `Preview of track ${track}, frame ${index + 1}`} />;
}

function remembered(source) {
  try { return JSON.parse(sessionStorage.getItem(`raw-frame:${source}`)) || {}; }
  catch { return {}; }
}

function Selection({ source, catalog }) {
  const [selection, setSelection] = useState(() => remembered(source));
  const [lastNumber, setLastNumber] = useState('');
  const [formatChoice, setFormatChoice] = useState('TIFF');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const active = useRef(null);
  const track = catalog.tracks.find(t => t.index === selection.track)
    || catalog.tracks.find(t => t.index === catalog.primaryTrack) || catalog.tracks[0];
  const index = Number.isInteger(selection.index) && selection.index >= 0 && selection.index < track.count
    ? selection.index : 0;
  const last = lastNumber === '' ? index : Number(lastNumber) - 1;
  const rangeValid = Number.isInteger(last) && last >= index && last < track.count && last - index < 16;
  const primary = track.index === catalog.primaryTrack;
  const formats = ['TIFF', 'CRX', ...(primary ? ['PNG', 'JPEG'] : []),
    ...(primary && index === 0 && last === 0 && catalog.calibratedFirstFrame ? ['DNG'] : [])];
  const format = formats.includes(formatChoice) ? formatChoice : 'TIFF';
  const page = Math.floor(index / PAGE) * PAGE;

  useEffect(() => () => active.current?.abort(), []);
  function select(trackId, i) {
    active.current?.abort();
    active.current = null;
    setBusy(false);
    const next = { track: trackId, index: i };
    setSelection(next);
    setLastNumber('');
    setError(null);
    try { sessionStorage.setItem(`raw-frame:${source}`, JSON.stringify(next)); } catch { /* optional persistence */ }
  }
  async function download() {
    if (!rangeValid || busy) return;
    const controller = new AbortController();
    active.current = controller;
    setBusy(true);
    setError(null);
    try {
      const blob = await rawFrameExport(source, track.index, index, last, format, controller.signal);
      if (controller.signal.aborted) return;
      const link = document.createElement('a');
      const url = URL.createObjectURL(blob);
      try {
        link.href = url;
        link.download = index === last
          ? `track-${track.index}-frame-${String(index).padStart(6, '0')}.${FORMATS[format][1]}`
          : `track-${track.index}-frames-${index}-${last}.zip`;
        link.click();
      } finally { window.setTimeout(() => URL.revokeObjectURL(url), 1000); }
    } catch (problem) {
      if (!controller.signal.aborted) setError(problem.message);
    } finally {
      if (active.current === controller && !controller.signal.aborted) setBusy(false);
    }
  }

  return <div className="raw-frame-browser">
    <label>Sensor track <select value={track.index} onChange={e => select(Number(e.target.value), 0)}>
      {catalog.tracks.map(t => <option key={t.index} value={t.index}>
        {t.index === catalog.primaryTrack ? 'Primary RAW' : 'Additional sensor'} · track {t.index}
      </option>)}
    </select></label>
    <p>{track.width} × {track.height} sensor pixels · Frame {index + 1} of {track.count}</p>
    <div className="raw-frame-browser__preview">
      <Preview key={`${track.index}-${index}`} source={source} track={track.index} index={index} size={960} />
    </div>
    <div className="raw-frame-browser__strip" aria-label="RAW frame thumbnails">
      {Array.from({ length: Math.min(PAGE, track.count - page) }, (_, n) => page + n).map(i =>
        <button type="button" key={`${track.index}-${i}`} aria-pressed={i === index} aria-label={`Frame ${i + 1}`}
          onClick={() => select(track.index, i)}>
          <Preview source={source} track={track.index} index={i} size={128} thumbnail />
          <span>{i + 1}</span>
        </button>)}
    </div>
    <div className="raw-frame-browser__controls">
      <button type="button" disabled={page === 0} onClick={() => select(track.index, page - PAGE)}>Previous frames</button>
      <button type="button" disabled={page + PAGE >= track.count} onClick={() => select(track.index, page + PAGE)}>Next frames</button>
      <label>Go to frame <input type="number" min={1} max={track.count} value={index + 1}
        onChange={e => {
          const n = e.target.valueAsNumber;
          if (Number.isInteger(n) && n >= 1 && n <= track.count) select(track.index, n - 1);
        }} /></label>
    </div>
    <div className="raw-frame-browser__controls">
      <label>Export through frame <input type="number" min={index + 1} max={Math.min(track.count, index + 16)}
        placeholder={String(index + 1)} value={lastNumber} onChange={e => setLastNumber(e.target.value)} /></label>
      <label>Export format <select value={format} onChange={e => setFormatChoice(e.target.value)}>
        {formats.map(f => <option key={f} value={f}>{FORMATS[f][0]}</option>)}
      </select></label>
      <button type="button" disabled={busy || !rangeValid} onClick={download}>
        {busy ? 'Preparing download…' : last === index ? 'Download frame' : 'Download range as ZIP'}
      </button>
    </div>
    {!rangeValid && <p>Select up to 16 consecutive frames.</p>}
    {error && <p role="alert">{error}</p>}
  </div>;
}

function Source({ source }) {
  const [result, setResult] = useState(null);
  useEffect(() => {
    const controller = new AbortController();
    rawFrameCatalog(source, controller.signal).then(catalog => {
      if (!controller.signal.aborted) setResult({ catalog });
    }).catch(error => {
      if (!controller.signal.aborted) setResult(error.status === 415
        ? { unavailable: true } : { error: error.message });
    });
    return () => controller.abort();
  }, [source]);
  if (result?.unavailable) return <p>This capture has no indexed RAW sensor frames.</p>;
  if (result?.error) return <p role="alert">{result.error}</p>;
  if (!result) return <p>Reading sensor tracks…</p>;
  return <Selection source={source} catalog={result.catalog} />;
}

export default function RawFrameBrowser({ jobId, frameId, source: selectedSource }) {
  if (!selectedSource && (!jobId || !frameId)) return null;
  const source = selectedSource || rawFrameSource(jobId, frameId);
  return <section aria-label="RAW frame browser"><Source key={source} source={source} /></section>;
}
