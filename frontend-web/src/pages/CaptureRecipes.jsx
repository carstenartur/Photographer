import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { getAllCameras } from '../api/cameraApi';
import {
  getCaptureRecipes, saveCaptureRecipe, deleteCaptureRecipe, startCaptureRecipe,
  getRecipeRuns, getRecipeRun, cancelRecipeRun, getRecipeCapabilities, downloadRecipeOriginal,
} from '../api/captureRecipeApi';
import './CaptureRecipes.css';

const initialRecipe = { name: 'My sequence', repeats: 1, intervalMillis: 1000, rampEvPerRepeat: 0,
  preferRaw: true, steps: [{ evOffset: 0, focusStep: 0, settleMillis: 0 }] };

export default function CaptureRecipes() {
  const [query] = useSearchParams();
  const [cameraId, setCameraId] = useState(query.get('camera') || '');
  const [cameras, setCameras] = useState([]);
  const [recipes, setRecipes] = useState([]);
  const [runs, setRuns] = useState([]);
  const [form, setForm] = useState(initialRecipe);
  const [capabilities, setCapabilities] = useState(null);
  const [selectedId, setSelectedId] = useState(null);
  const [selected, setSelected] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const hasRunning = runs.some((run) => run.status === 'RUNNING');
  const currentCapabilities = capabilities?.cameraId === cameraId ? capabilities : null;
  const supportedOffsets = currentCapabilities?.exposureStatus === 'AVAILABLE'
    ? currentCapabilities.exposure.supportedEv.map((ev) => ev - currentCapabilities.exposure.currentEv) : [];

  useEffect(() => {
    const abort = new AbortController();
    Promise.all([getAllCameras({ signal: abort.signal }), getCaptureRecipes({ signal: abort.signal }),
      getRecipeRuns({ signal: abort.signal })]).then(([available, saved, history]) => {
      if (!abort.signal.aborted) { setCameras(available); setRecipes(saved); setRuns(history); }
    }).catch((failure) => { if (!abort.signal.aborted) setError(failure.message); });
    return () => abort.abort();
  }, []);

  useEffect(() => {
    if (!hasRunning) return undefined;
    const abort = new AbortController();
    let timer;
    async function poll() {
      try {
        const history = await getRecipeRuns({ signal: abort.signal });
        if (!abort.signal.aborted) setRuns(history);
      } catch (failure) { if (!abort.signal.aborted) setError(failure.message); }
      if (!abort.signal.aborted) timer = setTimeout(poll, 1200);
    }
    timer = setTimeout(poll, 1200);
    return () => { abort.abort(); clearTimeout(timer); };
  }, [hasRunning]);

  useEffect(() => {
    if (!selectedId) return undefined;
    const abort = new AbortController();
    let timer;
    async function poll() {
      try {
        const run = await getRecipeRun(selectedId, { signal: abort.signal });
        if (!abort.signal.aborted) {
          setSelected(run);
          if (run.status === 'RUNNING') timer = setTimeout(poll, 1000);
        }
      } catch (failure) { if (!abort.signal.aborted) setError(failure.message); }
    }
    poll();
    return () => { abort.abort(); clearTimeout(timer); };
  }, [selectedId]);

  function field(name, value) { setForm((current) => ({ ...current, [name]: value })); }
  function stepField(index, name, value) {
    setForm((current) => ({ ...current, steps: current.steps.map((step, i) => i === index ? { ...step, [name]: Number(value) } : step) }));
  }
  async function action(work) {
    setBusy(true); setError('');
    try { await work(); } catch (failure) { setError(failure.message); } finally { setBusy(false); }
  }
  async function save(event) {
    event.preventDefault();
    await action(async () => {
      const saved = await saveCaptureRecipe(form);
      setRecipes((current) => [...current, saved]);
    });
  }
  async function start(id) {
    await action(async () => {
      const run = await startCaptureRecipe(id, cameraId);
      setRuns((current) => [run, ...current]); setSelected(run); setSelectedId(run.id);
    });
  }
  async function download(frame) {
    await action(async () => {
      const blob = await downloadRecipeOriginal(selected.id, frame.id);
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement('a');
      anchor.href = url; anchor.download = frame.fileName; anchor.click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    });
  }

  return <div className="page capture-recipes">
    <div className="page-header"><h1>Capture recipes</h1></div>
    <p>Combine real exposure steps, relative focus movement and timed repeats. Originals stay local and remain available after disconnecting the camera.</p>
    {error && <p role="alert" className="error">{error}</p>}
    <section className="form-card" aria-label="Recipe camera">
      <label>Camera<select value={cameraId} onChange={(event) => { setCameraId(event.target.value); setCapabilities(null); }}>
        <option value="">Select a camera</option>{cameras.map((camera) => <option key={camera.id} value={camera.id}>{camera.name}</option>)}
      </select></label>
      <button className="btn" disabled={!cameraId || busy} onClick={() => action(async () => setCapabilities({ ...await getRecipeCapabilities(cameraId), cameraId }))}>Check camera capabilities</button>
      {currentCapabilities && <p role="status">Exposure: {currentCapabilities.exposureStatus === 'AVAILABLE'
        ? `available, current ${currentCapabilities.exposure.currentEv} EV; ${currentCapabilities.exposure.supportedEv.length} supported settings from ${Math.min(...currentCapabilities.exposure.supportedEv)} to ${Math.max(...currentCapabilities.exposure.supportedEv)} EV. Exact offsets are available in the step inputs`
        : 'unavailable for this camera or mode; use zero EV offsets for ordinary captures'}. Relative focus: {currentCapabilities.focus ? 'available' : 'unavailable'}.</p>}
      <p className="muted">Close live preview and deactivate OBS sources before running a recipe. Exposure compensation requires a supported automatic exposure mode (Canon CCAPI: P, Av or Tv).</p>
    </section>

    <form className="form-card" onSubmit={save}>
      <h2>Compose a recipe</h2>
      <datalist id="supported-exposure-offsets">{supportedOffsets.map((ev) => <option key={ev} value={String(ev)} />)}</datalist>
      <div className="recipe-fields">
        <label>Recipe name<input required maxLength={80} value={form.name} onChange={(event) => field('name', event.target.value)} /></label>
        <label>Repeats<input type="number" min="1" max="1000" required value={form.repeats} onChange={(event) => field('repeats', Number(event.target.value))} /></label>
        <label>Minimum repeat interval (seconds)<input type="number" min="0" max="3600" step="0.1" required value={form.intervalMillis / 1000} onChange={(event) => field('intervalMillis', Math.round(Number(event.target.value) * 1000))} /></label>
        <label>EV ramp per repeat<input type="number" min="-10" max="10" step="any" value={form.rampEvPerRepeat} onChange={(event) => field('rampEvPerRepeat', Number(event.target.value))} /></label>
      </div>
      <div className="recipe-table"><table><thead><tr><th>Step</th><th>EV offset</th><th>Focus before capture</th><th>Settle (ms)</th><th>Actions</th></tr></thead><tbody>
        {form.steps.map((step, index) => <tr key={index}><td>{index + 1}</td>
          <td><input aria-label={`EV offset ${index + 1}`} type="number" min="-10" max="10" step="any" list="supported-exposure-offsets" value={step.evOffset} onChange={(event) => stepField(index, 'evOffset', event.target.value)} /></td>
          <td><select aria-label={`Focus step ${index + 1}`} value={step.focusStep} onChange={(event) => stepField(index, 'focusStep', event.target.value)}>
            <option value="0">No movement</option>{[-3, -2, -1, 1, 2, 3].map((value) => <option key={value} value={value}>{value < 0 ? 'Near' : 'Far'} · {Math.abs(value)}</option>)}
          </select></td>
          <td><input aria-label={`Settle time ${index + 1}`} type="number" min="0" max="10000" step="50" value={step.settleMillis} onChange={(event) => stepField(index, 'settleMillis', event.target.value)} /></td>
          <td><button type="button" className="btn" disabled={form.steps.length === 1} onClick={() => field('steps', form.steps.filter((_, i) => i !== index))}>Remove step {index + 1}</button></td>
        </tr>)}
      </tbody></table></div>
      <div className="recipe-actions">
        <button type="button" className="btn" disabled={form.steps.length >= 31} onClick={() => field('steps', [...form.steps, { evOffset: 0, focusStep: 0, settleMillis: 0 }])}>Add step</button>
        <label><input type="checkbox" checked={form.preferRaw} onChange={(event) => field('preferRaw', event.target.checked)} /> Prefer RAW when the capture backend offers it</label>
      </div>
      <p><strong>{form.steps.length * form.repeats} captures</strong> · EV offsets are relative to the camera’s starting setting. Each repeat adds the ramp. The complete exposure range is checked before the first focus movement or capture.</p>
      <p className="muted">Up to 1,000 captures and six hours per run. Intervals are measured from the start of a repeat; slow captures are never skipped. Focus is relative and stays at the final position. Exposure restoration is checked on completion, failure or cancellation; a failed restoration is reported separately.</p>
      <button className="btn btn-primary" disabled={busy || form.steps.length * form.repeats > 1000}>Save recipe</button>
    </form>

    <section className="form-card"><h2>Saved recipes</h2>
      {recipes.length === 0 && <p>No saved recipes yet.</p>}
      {recipes.map((saved) => <div className="recipe-saved" key={saved.id}>
        <div><strong>{saved.recipe.name}</strong><p>{saved.recipe.steps.length * saved.recipe.repeats} captures · {saved.recipe.repeats} repeats</p></div>
        <div className="recipe-actions"><button className="btn btn-primary" disabled={!cameraId || busy} onClick={() => start(saved.id)}>Start {saved.recipe.name}</button>
          <button className="btn" disabled={busy} onClick={() => setForm(saved.recipe)}>Edit a copy</button>
          <button className="btn" disabled={busy} onClick={() => action(async () => { await deleteCaptureRecipe(saved.id); setRecipes((current) => current.filter((item) => item.id !== saved.id)); })}>Delete recipe</button></div>
      </div>)}
    </section>

    <section className="form-card"><h2>Run history</h2>
      {runs.length === 0 && <p>No capture runs yet.</p>}
      {runs.map((run) => <div className="recipe-saved" key={run.id}>
        <div><strong>{run.recipe.name}</strong><p>{run.status} · {run.completedFrames ?? run.frames?.length ?? 0}/{run.recipe.steps.length * run.recipe.repeats} originals · {new Date(run.startedAt).toLocaleString()}</p>
          {run.failureCode && <p role="status">{run.failureCode}. Retained originals remain downloadable. An interrupted run is never restarted automatically.</p>}</div>
        <div className="recipe-actions"><button className="btn" onClick={() => { setSelected(null); setSelectedId(run.id); }}>Open {run.recipe.name}</button>
          {run.status === 'RUNNING' && <button className="btn" disabled={busy} onClick={() => action(() => cancelRecipeRun(run.id))}>Cancel run</button>}</div>
      </div>)}
    </section>
    {selected && <section className="form-card"><h2>Captured originals · {selected.recipe.name}</h2>
      <p>Original bytes, including RAW/C-RAW containers when supplied by the camera. Downloads are not previews or developed images.</p>
      {selected.frames.length === 0 && <p>No originals retained yet.</p>}
      <div className="recipe-table"><table><thead><tr><th>Frame</th><th>Camera file</th><th>EV offset</th><th>Size</th><th>Original</th></tr></thead><tbody>
        {selected.frames.map((frame) => <tr key={frame.id}><td>{frame.index + 1}</td><td>{frame.fileName}</td><td>{Number(frame.evOffset.toFixed(3))}</td><td>{(frame.bytes / 1024 / 1024).toFixed(2)} MiB</td>
          <td><button className="btn" disabled={busy} onClick={() => download(frame)}>Download original {frame.fileName}</button>{' '}
            {/\.cr3$/i.test(frame.fileName) && <Link className="btn" to={`/capture-recipes/runs/${encodeURIComponent(selected.id)}/frames/${encodeURIComponent(frame.id)}`}>Inspect RAW frames</Link>}
          </td></tr>)}
      </tbody></table></div>
    </section>}
  </div>;
}
