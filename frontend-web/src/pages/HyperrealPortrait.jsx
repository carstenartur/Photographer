import { useCallback, useEffect, useRef, useState } from 'react';
import { requestBlob } from '../api/auth';
import { getAllJobs } from '../api/jobApi';
import FramePreview from '../components/FramePreview';
import { unpackPortrait } from '../api/portraitCaptureApi';
import PortraitCapture from './PortraitCapture';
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
  POSE: 'Pose changed', MOTION: 'Poor local match', DISABLED: 'Blend disabled', NOT_SHARPER: 'No selected detail' };

const areaNames = { NOSE: 'Nose', LEFT_EYE: 'Left eye', RIGHT_EYE: 'Right eye', MOUTH: 'Mouth',
  LEFT_EAR: 'Left ear', RIGHT_EAR: 'Right ear', HAIR: 'Hair', CHIN: 'Chin', NECK: 'Neck' };
const decision = { OUTSIDE: 'Outside frame', LOW_DETAIL: 'Little texture', MOTION: 'No reliable match',
  NO_PEAK: 'No distinct focus peak', SOFT: 'Below best detail', RETAINED: 'Detail retained', IMPROVED: 'Detail improved' };

function Comparison({ result, onRestack }) {
  const [selected, setSelected] = useState('');
  const [markers, setMarkers] = useState({});
  const [visible, setVisible] = useState(true);
  const [split, setSplit] = useState(50);
  const [zoom, setZoom] = useState(false);
  const before = useBlob(result.original);
  const after = useBlob(result.portrait);
  const { report } = result;
  const areas = report.focusAreas || [];
  const supported = a => (a.state === 'RETAINED' || a.state === 'IMPROVED')
    && !report.unresolvedAreas?.includes(a.area);
  const checked = areas.filter(supported).length;
  const changed = Object.keys(markers).length > 0;
  const current = markers[selected] || areas.find(a => a.area === selected);
  function move(x, y) {
    setMarkers({ ...markers, [selected]: { x: Math.round(Math.max(0, Math.min(report.width - 1, x))),
      y: Math.round(Math.max(0, Math.min(report.height - 1, y))) } });
  }
  const donors = report.frames.filter(f => f.use === 'CONTRIBUTED').length;
  return <section className="hp-output card" aria-label="Portrait comparison">
    <div className="hp-between">
      <strong>Reference · {report.reference}</strong>
      <button type="button" className="btn" aria-pressed={zoom} onClick={() => setZoom(!zoom)}>
        {zoom ? 'Fit image' : 'Actual pixels'}
      </button>
      <strong>Portrait</strong>
    </div>
    {areas.length > 0 && <div className="hp-between">
      <strong>{checked} of {areas.length} checks near peak detail</strong>
      <button type="button" className="btn" aria-pressed={visible} onClick={() => { setVisible(!visible); setSelected(''); }}>
        {visible ? 'Hide markers' : 'Show markers'}</button>
    </div>}
    <div className="hp-scroll">
      <div className="hp-wipe" style={{ width: zoom ? report.width : '100%' }}>
        <img ref={before} alt="Developed reference" />
        <img ref={after} alt="Hyperreal result" style={{ clipPath: 'inset(0 0 0 ' + split + '%)' }} />
        <i style={{ left: split + '%' }} />
        {visible && areas.map((a, i) => {
          const point = markers[a.area] || a;
          return <span aria-hidden="true" key={a.area} className="hp-point" data-good={supported(a)}
            data-active={a.area === selected} style={{ left: 100 * point.x / report.width + '%',
              top: 100 * point.y / report.height + '%' }}>{i + 1}</span>;
        })}
        {selected && <button className="hp-place" type="button" aria-label={'Place ' + areaNames[selected]}
          onClick={e => {
            if (e.detail === 0) return;
            const box = e.currentTarget.getBoundingClientRect();
            move((e.clientX - box.left) * report.width / box.width, (e.clientY - box.top) * report.height / box.height);
          }} onKeyDown={e => {
            if (!['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(e.key)) return;
            e.preventDefault();
            move(current.x + (e.key === 'ArrowRight') - (e.key === 'ArrowLeft'),
              current.y + (e.key === 'ArrowDown') - (e.key === 'ArrowUp'));
          }} />}
      </div>
    </div>
    <input type="range" min="0" max="100" aria-label="Compare reference and portrait"
      value={split} onChange={event => setSplit(event.target.value)} />
    {areas.length > 0 && <section aria-label="Head focus checks" className="hp-checks">
      <p>{report.unresolvedAreas ? 'Checks compare final detail and exposure with the calibration.'
        : 'These are relative measurements before finishing.'} Check that the numbered points fall on the intended
        features. Left and right refer to the picture.{onRestack && ' Select a feature to move its marker.'}</p>
      <div className="hp-list">
        {areas.map((a, i) => <button key={a.area} type="button" disabled={!onRestack} aria-pressed={selected === a.area}
          data-good={supported(a)} onClick={() => { setVisible(true); setSelected(selected === a.area ? '' : a.area); }}>
          <strong>{i + 1} · {areaNames[a.area]}</strong>
          <span>{decision[a.state]}</span>
          <small>{a.peakFrame > 0 && a.comparableFrames > 1 ? 'Best frame ' + a.peakFrame : 'Check position'}</small>
        </button>)}
      </div>
      {selected && <p>Click the image or use arrow keys on it to adjust {areaNames[selected].toLowerCase()}.
        Position ({current.x}, {current.y}). Keep eye and mouth markers close to the landmarks.</p>}
      {changed && <div className="card-actions">
        <button type="button" className="btn btn-primary" onClick={() => onRestack(report.reference, markers)}>
          Recheck with frame {report.reference}</button>
        <button type="button" className="btn" onClick={() => setMarkers({})}>Undo moves</button>
        <span>Measurements and downloads still reflect the previous positions.</span>
      </div>}
      {checked < areas.length && <p>Inspect the flagged areas. If needed, capture additional focus positions with
        the same expression. Flat or obscured areas can remain inconclusive.</p>}
    </section>}
    {report.unresolvedAreas?.length > 0 && <p role="alert">Inspect unconfirmed final detail in
      {' '}{report.unresolvedAreas.map(area => areaNames[area] || area.toLowerCase().replaceAll('_', ' ')).join(', ')}.</p>}
    {report.liftedPixels != null && <p>{report.liftedPixels.toLocaleString()} of {report.shadowPixels.toLocaleString()}
      {' '}dark reference pixels brightened. Check for noise in dark hair and skin.</p>}
    <p role="status">{report.width} × {report.height} · {report.source} · {donors
      ? donors + ' additional frame(s) blended' : 'Reference only. No multi-frame gain.'}</p>
    <p>Inspect eyelids, lips and hair at actual size. Check for double edges and lost texture.
      {report.settings.doubleSize && ' The left side shows an enlarged reference.'}</p>
    <details>
      <summary>Frame decisions and quality checks</summary>
      <ol>{report.frames.map(f => <li key={f.position}>{reason[f.use] || f.use}
        {f.focus != null && f.ev != null && <> · position {f.focus + 1} · {Number(f.ev.toFixed(3))} EV</>}</li>)}</ol>
      {areas.length > 0 ? <p>{report.blendedPixels.toLocaleString()} pixels changed during fusion.
        {' '}{report.rejectedChanges.toLocaleString()} patch matches were rejected.</p>
        : <p>{report.blendedPixels.toLocaleString()} pixels received samples.
          {' '}{report.rejectedEdges.toLocaleString()} conflicting edge samples and
          {' '}{report.rejectedChanges.toLocaleString()} large changes were blocked.</p>}
      {report.unresolvedAreas == null && <p>{report.clippedPixels.toLocaleString()} pixels clipped during adjustment.</p>}
    </details>
    <div className="card-actions">
      <button type="button" className="btn btn-primary" onClick={() => save(result.portrait, 'hyperreal-portrait.png')}>Download PNG</button>
      <button type="button" className="btn" onClick={() => save(result.bundle, 'hyperreal-portrait.zip')}>
        {onRestack ? 'Both images + report' : 'Download ZIP with TIFF and report'}</button>
    </div>
  </section>;
}

export default function HyperrealPortrait() {
  const [capture, setCapture] = useState(false);
  const [jobs, setJobs] = useState([]);
  const [jobId, setJobId] = useState('');
  const [files, setFiles] = useState([]);
  const [reference, setReference] = useState(0);
  const [texture, setTexture] = useState(35);
  const [light, setLight] = useState(0);
  const regularBlend = useState(70);
  const stackBlend = useState(100);
  const [focusStack, setFocusStack] = useState(false);
  const [blend, setBlend] = focusStack ? stackBlend : regularBlend;
  const [targets, setTargets] = useState({});
  const [doubleSize, setDoubleSize] = useState(false);
  const [result, setResult] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const controller = useRef(null);
  const job = jobs.find(j => j.id === jobId);
  const frames = job?.frames ?? files;
  const canDouble = !focusStack && frames.length >= 3 && blend > 0;
  useEffect(() => {
    let active = true;
    getAllJobs().then(list => {
      if (active) setJobs(list.filter(j => j.status === 'COMPLETED' && j.frames?.length && j.frames.length <= 12));
    }).catch(() => { if (active) setError('Stored series unavailable. You can still upload files.'); });
    return () => { active = false; controller.current?.abort(); };
  }, []);

  function changeSource(id, next = []) {
    setJobId(id);
    setTargets({});
    setFiles(next);
    setReference(0);
    setDoubleSize(false);
    setResult(null);
    setError('');
  }

  function selectReference(position) {
    setReference(position);
    setTargets({});
    setResult(null);
    setError('');
  }

  async function renderPortrait(pin = reference, points = targets) {
    setError('');
    setResult(null);
    setBusy(true);
    const task = new AbortController();
    controller.current = task;
    try {
      const body = new FormData();
      if (jobId) body.append('jobId', jobId);
      else files.forEach(file => body.append('frames', file));
      if (focusStack && Object.keys(points).length) {
        body.append('targets', Object.entries(points).map(([name, p]) => [name, p.x, p.y].join(',')).join('|'));
      }
      const settings = { reference: pin, focusStack, texture, light, blend, doubleSize: canDouble && doubleSize };
      Object.entries(settings).forEach(([key, value]) => body.append(key, String(value)));
      const bundle = await requestBlob('/analysis/hyperreal-portrait', { method: 'POST', body, signal: task.signal });
      const portrait = await unpackPortrait(bundle);
      if (!task.signal.aborted) setResult(portrait);
    } catch (failure) {
      if (!task.signal.aborted) setError(failure.message);
    } finally {
      if (!task.signal.aborted) setBusy(false);
    }
  }

  if (capture) return <div className="page hp">
    <h1>Hyperreal Portrait</h1>
    <PortraitCapture onBack={() => { setResult(null); setCapture(false); }} onResult={setResult}>
      {result && <Comparison result={result} />}
    </PortraitCapture>
  </div>;

  return <div className="page hp">
    <div className="hp-between">
      <h1>Hyperreal Portrait</h1>
      <a className="btn" href="/assets/portrait-gallery/index.html" target="_blank" rel="noopener noreferrer">Before and after gallery</a>
      <button type="button" className="btn" disabled={busy} onClick={() => {
        changeSource('');
        setCapture(true);
      }}>Use camera · Focus + HDR</button>
    </div>
    <p>{focusStack ? 'Use 2–12 focus positions with a steady pose and expression.'
      : 'Use 1–12 photos. The reference protects the eyes and mouth.'}
      {' '}Choose upright photos of the same person with matching framing. Photographer processes them on this server.</p>
    <form onSubmit={e => { e.preventDefault(); renderPortrait(); }} onChange={() => { setResult(null); setError(''); }}>
      <fieldset className="card" disabled={busy}>
        <legend>Portrait series</legend>
        <div className="hp-modes">
          {['Protect expression', 'Stack focus across head'].map((name, i) => <button key={name}
            type="button" aria-pressed={focusStack === Boolean(i)} onClick={() => {
              if (focusStack === Boolean(i)) return;
              setFocusStack(Boolean(i));
              setDoubleSize(false);
              setTargets({});
              setError('');
              setResult(null);
            }}>{name}</button>)}
        </div>
        {focusStack && <p>Matching detail may come from other frames, including near eyes and lips.
          Inspect expression, ears and hair after stacking. Output uses native size.</p>}
        <label>Source
          <select value={jobId} onChange={e => changeSource(e.target.value)}>
            <option value="">Upload photos</option>
            {jobs.map(j => <option key={j.id} value={j.id}>Job {j.id.slice(0, 8)} · {j.frames.length} frames</option>)}
          </select>
        </label>
        {!job && <label>JPEG, PNG, BMP or CR3 · same dimensions
          <small> · Default upload limit 50 MB total. For larger sets, select a stored job.</small>
          <input type="file" multiple accept=".jpg,.jpeg,.png,.bmp,.cr3" onChange={e => changeSource('', [...e.target.files])} />
        </label>}
        {frames.length > 0 && frames.length <= 12 && <>
          <p>Pick the expression to keep. Automatic selection favours sharp eyes and can miss a blink.</p>
          <div className="hp-strip">
            <button type="button" aria-pressed={reference === 0} onClick={() => selectReference(0)}>Auto</button>
            {frames.map((file, i) => <button key={i} type="button" aria-pressed={reference === i + 1}
              aria-label={'Use frame ' + (i + 1)} title={job ? file : file.name}
              onClick={() => selectReference(i + 1)}>
              {job ? <FramePreview jobId={job.id} frameId={file} alt="" /> : <Thumbnail file={file} />}
              <span>{i + 1}</span>
            </button>)}
          </div>
        </>}
      </fieldset>
      <fieldset className="card" disabled={busy}>
        <legend>Finish</legend>
        {[[texture, setTexture, 'Texture', 0, 100], [light, setLight, 'Midtone light', -50, 50],
          [blend, setBlend, 'Frame blend', focusStack ? 1 : 0, 100]].map(([value, set, label, min, max]) =>
          <label key={label} className="hp-between">{label}
            <input aria-label={label} type="range" min={min} max={max} value={value}
              onChange={e => set(Number(e.target.value))} /><span>{value}</span>
          </label>)}
        <label><input type="checkbox" checked={canDouble && doubleSize} disabled={!canDouble}
          onChange={e => setDoubleSize(e.target.checked)} /> Experimental 2× · needs distinct subpixel shifts</label>
        <button className="btn btn-primary" disabled={frames.length < (focusStack ? 2 : 1) || frames.length > 12} type="submit">
          {busy ? 'Processing…' : focusStack ? 'Stack portrait' : 'Create portrait'}
        </button>
      </fieldset>
    </form>
    {frames.length > 12 && <p role="alert">Select at most 12 frames.</p>}
    {error && <p role="alert">{error}</p>}
    {Object.keys(targets).length > 0 && <button type="button" className="btn" disabled={busy}
      onClick={() => selectReference(reference)}>Reset custom markers</button>}
    {result && <Comparison result={result} onRestack={(pin, edits) => {
      const updated = { ...targets, ...edits };
      setReference(pin);
      setTargets(updated);
      renderPortrait(pin, updated);
    }} />}
  </div>;
}
