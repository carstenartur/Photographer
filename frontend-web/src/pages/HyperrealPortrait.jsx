import { useCallback, useEffect, useRef, useState } from 'react';
import { requestBlob } from '../api/auth';
import { getAllJobs } from '../api/jobApi';
import FramePreview from '../components/FramePreview';
import './HyperrealPortrait.css';

function useBlob(blob) {
  return useCallback(node => {
    if (!node || !blob) return;
    const url = URL.createObjectURL(blob);
    node.src = url;
    return () => URL.revokeObjectURL(url);
  }, [blob]);
}

function save(blob, filename) {
  const link = document.createElement('a');
  link.href = URL.createObjectURL(blob);
  link.download = filename;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 1000);
}

function Thumbnail({ file }) {
  const raw = /\.cr3$/i.test(file.name);
  const preview = useBlob(raw ? null : file);
  return raw ? <strong>CR3</strong> : <img ref={preview} alt="" />;
}

const reason = { REFERENCE: 'Reference', CONTRIBUTED: 'Blended', NO_FACE: 'No usable face',
  POSE: 'Pose changed', MOTION: 'Poor local match', DISABLED: 'Blend disabled' };

function Comparison({ result }) {
  const [split, setSplit] = useState(50);
  const [zoom, setZoom] = useState(false);
  const before = useBlob(result.original);
  const after = useBlob(result.portrait);
  const { report } = result;
  const donors = report.frames.filter(f => f.use === 'CONTRIBUTED').length;
  return <section className="hp-output card" aria-label="Portrait comparison">
    <div className="hp-between">
      <strong>Reference · {report.reference}</strong>
      <button type="button" className="btn" aria-pressed={zoom} onClick={() => setZoom(!zoom)}>
        {zoom ? 'Fit image' : 'Actual pixels'}
      </button>
      <strong>Portrait</strong>
    </div>
    <div className="hp-scroll">
      <div className="hp-wipe" style={{ width: zoom ? report.width : '100%' }}>
        <img ref={before} alt="Developed reference" />
        <img ref={after} alt="Hyperreal result" style={{ clipPath: 'inset(0 0 0 ' + split + '%)' }} />
        <i style={{ left: split + '%' }} />
      </div>
    </div>
    <input type="range" min="0" max="100" aria-label="Compare reference and portrait"
      value={split} onChange={event => setSplit(event.target.value)} />
    <p role="status">{report.width} × {report.height} · {report.source} · {donors
      ? donors + ' additional frame(s) blended' : 'Reference only. No multi-frame gain.'}</p>
    <p>Inspect eyelids, lips and hair at actual size. Check for double edges and lost texture.
      {report.settings.doubleSize && ' The left side shows an enlarged reference.'}</p>
    <details>
      <summary>Frame decisions and quality checks</summary>
      <ol>{report.frames.map(f => <li key={f.position}>{reason[f.use]}</li>)}</ol>
      <p>{report.blendedPixels.toLocaleString()} pixels received samples.
        {' '}{report.rejectedEdges.toLocaleString()} conflicting edge samples and
        {' '}{report.rejectedChanges.toLocaleString()} large changes were blocked.
        {' '}{report.clippedPixels.toLocaleString()} pixels clipped during adjustment.</p>
    </details>
    <div className="card-actions">
      <button type="button" className="btn btn-primary" onClick={() => save(result.portrait, 'hyperreal-portrait.png')}>Download PNG</button>
      <button type="button" className="btn" onClick={() => save(result.bundle, 'hyperreal-portrait.zip')}>Both images + report</button>
    </div>
  </section>;
}

export default function HyperrealPortrait() {
  const [jobs, setJobs] = useState([]);
  const [jobId, setJobId] = useState('');
  const [files, setFiles] = useState([]);
  const [reference, setReference] = useState(0);
  const [texture, setTexture] = useState(35);
  const [light, setLight] = useState(0);
  const [blend, setBlend] = useState(70);
  const [doubleSize, setDoubleSize] = useState(false);
  const [result, setResult] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const controller = useRef(null);
  const job = jobs.find(j => j.id === jobId);
  const frames = job?.frames ?? files;
  const canDouble = frames.length >= 3 && blend > 0;
  useEffect(() => {
    let active = true;
    getAllJobs().then(list => {
      if (active) setJobs(list.filter(j => j.status === 'COMPLETED' && j.frames?.length && j.frames.length <= 12));
    }).catch(() => { if (active) setError('Stored series unavailable. You can still upload files.'); });
    return () => { active = false; controller.current?.abort(); };
  }, []);

  function changeSource(id, next = []) {
    setJobId(id);
    setFiles(next);
    setReference(0);
    setDoubleSize(false);
    setResult(null);
    setError('');
  }

  async function renderPortrait(event) {
    event.preventDefault();
    setError('');
    setResult(null);
    setBusy(true);
    const task = new AbortController();
    controller.current = task;
    try {
      const body = new FormData();
      if (jobId) body.append('jobId', jobId);
      else files.forEach(file => body.append('frames', file));
      const settings = { reference, texture, light, blend, doubleSize: canDouble && doubleSize };
      Object.entries(settings).forEach(([key, value]) => body.append(key, String(value)));
      const bundle = await requestBlob('/analysis/hyperreal-portrait', { method: 'POST', body, signal: task.signal });
      const { default: JSZip } = await import('jszip');
      const zip = await JSZip.loadAsync(await bundle.arrayBuffer());
      const [original, portrait, report] = await Promise.all([
        zip.file('reference.png').async('blob'), zip.file('portrait.png').async('blob'),
        zip.file('report.json').async('string'),
      ]);
      if (!task.signal.aborted) setResult({ bundle, report: JSON.parse(report),
        original: original.slice(0, original.size, 'image/png'), portrait: portrait.slice(0, portrait.size, 'image/png') });
    } catch (failure) {
      if (!task.signal.aborted) setError(failure.message);
    } finally {
      if (!task.signal.aborted) setBusy(false);
    }
  }

  return <div className="page hp">
    <h1>Hyperreal Portrait</h1>
    <p>Use 1–12 upright photos of the same person with matching framing. Photographer processes them on this server.
      Eyes and mouth are protected using the reference face.</p>
    <form onSubmit={renderPortrait} onChange={() => { setResult(null); setError(''); }}>
      <fieldset className="card" disabled={busy}>
        <legend>Portrait series</legend>
        <label>Source
          <select value={jobId} onChange={e => changeSource(e.target.value)}>
            <option value="">Upload photos</option>
            {jobs.map(j => <option key={j.id} value={j.id}>Job {j.id.slice(0, 8)} · {j.frames.length} frames</option>)}
          </select>
        </label>
        {!job && <label>JPEG, PNG or CR3 · same dimensions
          <small> · Default upload limit 50 MB total. For larger sets, select a stored job.</small>
          <input type="file" multiple accept=".jpg,.jpeg,.png,.cr3" onChange={e => changeSource('', [...e.target.files])} />
        </label>}
        {frames.length > 0 && frames.length <= 12 && <>
          <p>Pick the expression to keep. Automatic selection favours sharp eyes and can miss a blink.</p>
          <div className="hp-strip">
            <button type="button" aria-pressed={reference === 0} onClick={() => { setReference(0); setResult(null); }}>Auto</button>
            {frames.map((file, i) => <button key={i} type="button" aria-pressed={reference === i + 1}
              aria-label={'Use frame ' + (i + 1)} title={job ? file : file.name}
              onClick={() => { setReference(i + 1); setResult(null); setError(''); }}>
              {job ? <FramePreview jobId={job.id} frameId={file} alt="" /> : <Thumbnail file={file} />}
              <span>{i + 1}</span>
            </button>)}
          </div>
        </>}
      </fieldset>
      <fieldset className="card" disabled={busy}>
        <legend>Finish</legend>
        {[[texture, setTexture, 'Texture', 0, 100], [light, setLight, 'Midtone light', -50, 50],
          [blend, setBlend, 'Frame blend', 0, 100]].map(([value, set, label, min, max]) =>
          <label key={label} className="hp-between">{label}
            <input aria-label={label} type="range" min={min} max={max} value={value}
              onChange={e => set(Number(e.target.value))} /><span>{value}</span>
          </label>)}
        <label><input type="checkbox" checked={canDouble && doubleSize} disabled={!canDouble}
          onChange={e => setDoubleSize(e.target.checked)} /> Experimental 2× · needs distinct subpixel shifts</label>
        <button className="btn btn-primary" disabled={!frames.length || frames.length > 12} type="submit">
          {busy ? 'Processing…' : 'Create portrait'}
        </button>
      </fieldset>
    </form>
    {frames.length > 12 && <p role="alert">Select at most 12 frames.</p>}
    {error && <p role="alert">{error}</p>}
    {result && <Comparison result={result} />}
  </div>;
}
