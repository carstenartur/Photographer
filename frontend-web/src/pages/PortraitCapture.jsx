import { useEffect, useRef, useState } from 'react';
import { getAllCameras, getLiveViewImage } from '../api/cameraApi';
import { cancelRecipeRun, getRecipeCapabilities, getRecipeRun, getRecipeRuns } from '../api/captureRecipeApi';
import { planPortrait, renderPortraitRun, startCalibration, startPortrait, unpackPortrait } from '../api/portraitCaptureApi';

const ev = value => (value > 0 ? '+' : '') + Number(value.toFixed(3)) + ' EV';
const focus = step => (step < 0 ? 'Near' : 'Far') + ' · ' + Math.abs(step);
const labels = items => items.map(s => s.toLowerCase().replaceAll('_', ' ')).join(', ');
const regions = (shot, suffix) => labels(shot.areas.filter(area => area.endsWith(suffix))
  .map(area => area.slice(0, -suffix.length))) || '—';
const issues = {
  EXPOSURE_RESTORE_FAILED: 'Could not restore exposure compensation. Check the camera before shooting again.',
  PORTRAIT_INCOMPLETE: 'Some originals are missing. Check the connection and repeat the series.',
  CAPABILITY_UNAVAILABLE: 'Required camera controls are unavailable. Check the mode and connection.',
  RECIPE_UNSUPPORTED: 'Check the focus settings and exposure offsets for this camera.',
  CAPTURE_OR_STORAGE_FAILED: 'Check the camera connection and available space for originals.',
  APPLICATION_RESTARTED: 'Photographer restarted during capture. Review the saved originals before starting again.',
  CAMERA_CLEANUP_FAILED: 'The camera did not return to idle. Check the camera before shooting again.',
  PORTRAIT_PREVIEW_UNUSABLE: 'Make sure one upright face is visible in the preview.',
  PORTRAIT_SCENE_CHANGED: 'Check the pose and lighting or repeat the tests.',
  PORTRAIT_SETTINGS_CHANGED: 'Restore the original camera settings or repeat the tests.',
  PORTRAIT_WINDOW_EXCEEDED: 'The series exceeded the time limit. Review the plan before retrying.',
};
const stage = run => run.portraitPhase === 'CALIBRATION' ? 'Test series' : 'Final series';
const status = run => run.status[0] + run.status.slice(1).toLowerCase();
const isPortrait = run => ['CALIBRATION', 'FINAL'].includes(run.portraitPhase);

function Calibration({ cameras, busy, perform, openRun }) {
  const [cameraId, setCameraId] = useState('');
  const [capabilities, setCapabilities] = useState(null);
  const [positions, setPositions] = useState(4);
  const [focusStep, setFocusStep] = useState(1);
  const [settleMillis, setSettle] = useState(100);
  const [offsets, setOffsets] = useState([0]);
  const choices = capabilities?.choices ?? [];
  const count = positions * offsets.length;

  function checkCamera() {
    setCapabilities(null);
    perform('Checking camera', async () => {
      const current = await getRecipeCapabilities(cameraId);
      const exposure = current.exposure;
      const available = exposure?.supportedEv.map(value => value - exposure.currentEv)
        .filter(offset => offset !== 0 && Math.abs(offset) <= 10) ?? [];
      setCapabilities({ ...current, choices: available });
      const best = available.toSorted((a, b) => Math.abs(a - 1) - Math.abs(b - 1))[0];
      setOffsets(best === undefined ? [0] : [0, best]);
    });
  }

  return <form className="hp-capture-form" onSubmit={event => {
    event.preventDefault();
    perform('Starting tests', async () => openRun(await startCalibration({
      cameraId, positions, focusStep, settleMillis, offsets,
    })));
  }}>
    <fieldset className="card" disabled={busy}>
      <legend>Test the setup</legend>
      <p>Set the first focus position and note how to return to it. Keep the same zoom, aperture,
        distance and lighting. Close other live previews before shooting.</p>
      <label>Camera<select required value={cameraId} onChange={event => {
        setCameraId(event.target.value);
        setCapabilities(null);
      }}>
        <option value="">Select a camera</option>
        {cameras.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select></label>
      <button type="button" className="btn" disabled={!cameraId} onClick={checkCamera}>Check camera</button>
      {capabilities && (!capabilities.focus || choices.length === 0 || capabilities.exposureStatus !== 'AVAILABLE'
        ? <p role="alert">This setup needs relative focus control and adjustable exposure compensation.
          Check the camera mode and connection.</p>
        : <>
          <p>Starting compensation {ev(capabilities.exposure.currentEv)}. Test each position at the starting setting
            and up to three additional offsets.</p>
          <div className="hp-fields">
            <label>Focus positions<input type="number" min="2" max="8" required value={positions}
              onChange={event => setPositions(Number(event.target.value))} /></label>
            <label>Between positions<select value={focusStep} onChange={event => setFocusStep(Number(event.target.value))}>
              {[1, 2, 3, -1, -2, -3].map(step => <option key={step} value={step}>{focus(step)}</option>)}
            </select></label>
            <label>Settling time (ms)<input type="number" min="0" max="2000" required value={settleMillis}
              onChange={event => setSettle(Number(event.target.value))} /></label>
          </div>
          {offsets.slice(1).map((value, i) => <div key={i} className="hp-offset">
            <label>Additional EV offset {i + 1}
              <select value={value} onChange={event => setOffsets(offsets.with(i + 1, Number(event.target.value)))}>
                {choices.map(step => <option key={step} value={step} disabled={step !== value && offsets.includes(step)}>
                  {ev(step)}</option>)}
              </select>
            </label>
            {offsets.length > 2 && <button className="btn" type="button"
              onClick={() => setOffsets(offsets.filter(offset => offset !== value))}>Remove offset {i + 1}</button>}
          </div>)}
          {offsets.length < 4 && choices.some(step => !offsets.includes(step)) &&
            <button type="button" className="btn" onClick={() => setOffsets([...offsets, choices.find(step => !offsets.includes(step))])}>
              Add exposure</button>}
          <p>{positions} positions × {offsets.length} exposures. Test originals transfer individually.
            Focus stays at the last position.</p>
          {count > 24 && <p role="alert">Reduce the test series to 24 frames or fewer.</p>}
          <button type="submit" className="btn btn-primary" disabled={count > 24}>Capture {count} test photos</button>
        </>)}
    </fieldset>
  </form>;
}

function FinalPlan({ run, busy, perform, openRun }) {
  const [maxMillis, setMillis] = useState(3000);
  const [maxFrames, setFrames] = useState(12);
  const [plan, setPlan] = useState(null);
  const [confirmed, setConfirmed] = useState(false);
  const [preview, setPreview] = useState(null);
  const limits = { maxMillis, maxFrames };

  function reset() {
    setPlan(null);
    setConfirmed(false);
    setPreview(null);
  }

  function previewPose() {
    setConfirmed(false);
    setPreview(null);
    perform('Fetching preview', async () => {
      const image = await getLiveViewImage(plan.cameraId);
      if (!image) throw new Error('No preview available. Check the setup on the camera.');
      setPreview(image);
    });
  }

  return <>
    <form className="hp-capture-form" onChange={reset} onSubmit={event => {
      event.preventDefault();
      reset();
      perform('Measuring test photos', async () => setPlan(await planPortrait(run.id, limits)));
    }}>
      <fieldset className="card" disabled={busy}>
        <legend>Plan the final series</legend>
        <div className="hp-fields">
          <label>Maximum time (ms)<input type="number" min="100" max="60000" required value={maxMillis}
            onChange={event => setMillis(Number(event.target.value))} /></label>
          <label>Maximum photos<input type="number" min="2" max="24" required value={maxFrames}
            onChange={event => setFrames(Number(event.target.value))} /></label>
        </div>
        <button type="submit" className="btn btn-primary">Calculate plan</button>
      </fieldset>
    </form>
    {plan && <section className="card hp-plan" aria-label="Planned series">
      <h2>{plan.ready ? plan.shots.length + ' final photos · ' + plan.estimatedMillis + ' ms estimated'
        : 'No suitable series yet'}</h2>
      <p>Tested {plan.positions} positions moving {focus(plan.focusStep)} from the start.
        Base {ev(plan.baseEv)} with offsets {plan.offsets.map(ev).join(', ')}.
        Allow {plan.settleMillis} ms to settle.</p>
      <p>{plan.deferred ? 'Originals transfer after the series.' : 'Originals transfer between shots.'}
        {' '}Actual timing can vary.</p>
      {plan.shots.length > 0 && <div className="hp-plan-table">
        <table><thead><tr><th>Shot</th><th>Focus position</th><th>Offset</th><th>Shadow detail</th><th>Highlight detail</th></tr></thead>
          <tbody>{plan.shots.map((shot, i) => <tr key={shot.index}>
            <td>{i + 1}</td><td>{shot.position + 1}</td><td>{ev(shot.evOffset)}</td>
            <td>{regions(shot, '_SHADOWS')}</td><td>{regions(shot, '_HIGHLIGHTS')}</td>
          </tr>)}</tbody>
        </table>
      </div>}
      {plan.reason && <p role={plan.ready ? 'status' : 'alert'}>{plan.reason}</p>}
      {plan.missing.length > 0 && <p role="alert">Missing detail in {labels(plan.missing)}.</p>}
      {plan.ready && <fieldset disabled={busy}>
        <legend>Capture a fresh series</legend>
        <p>Return focus to the first test position. If the light, zoom, distance or pose has changed,
          repeat the tests. Only the new photos will form the portrait.</p>
        <button type="button" className="btn" onClick={previewPose}>Check preview</button>
        {preview && <img className="hp-preview" src={preview} alt="Camera snapshot for checking the pose" />}
        <label><input type="checkbox" checked={confirmed} onChange={event => setConfirmed(event.target.checked)} />
          I restored the starting focus and checked the pose, lighting and camera settings.</label>
        <button type="button" className="btn btn-primary" disabled={!confirmed} onClick={() => {
          setConfirmed(false);
          perform('Starting final series', async () => openRun(await startPortrait(run.id, limits,
            plan.shots.map(shot => shot.index))));
        }}>Capture final series</button>
      </fieldset>}
    </section>}
  </>;
}

export default function PortraitCapture({ onBack, onResult, children }) {
  const [cameras, setCameras] = useState([]);
  const [history, setHistory] = useState([]);
  const [lookup, setLookup] = useState('');
  const [run, setRun] = useState(null);
  const [action, setAction] = useState('');
  const [error, setError] = useState('');
  const [pollError, setPollError] = useState('');
  const [cancelling, setCancelling] = useState(false);
  const renderTask = useRef(null);
  const active = run?.status === 'RUNNING' ? run.id : null;
  const busy = Boolean(active || action);
  const cameraName = id => cameras.find(camera => camera.id === id)?.name || id;

  useEffect(() => {
    const abort = new AbortController();
    const options = { signal: abort.signal };
    const fail = failure => { if (!abort.signal.aborted) setError(failure.message); };
    getAllCameras(options).then(list => {
      if (!abort.signal.aborted) setCameras(list);
    }).catch(fail);
    getRecipeRuns(options).then(list => {
      if (!abort.signal.aborted) setHistory(current => [
        ...current, ...list.filter(item => isPortrait(item) && !current.some(saved => saved.id === item.id)),
      ]);
    }).catch(fail);
    return () => { abort.abort(); renderTask.current?.abort(); };
  }, []);

  useEffect(() => {
    if (!active) return;
    const abort = new AbortController();
    let timer;
    async function poll() {
      try {
        const updated = await getRecipeRun(active, { signal: abort.signal });
        if (abort.signal.aborted) return;
        setPollError('');
        setRun(updated);
        if (updated.status !== 'RUNNING') {
          setHistory(list => [updated, ...list.filter(item => item.id !== updated.id)]);
          return;
        }
      } catch (failure) {
        if (abort.signal.aborted) return;
        setPollError(failure.message + ' Retrying the status check.');
      }
      timer = setTimeout(poll, 1000);
    }
    timer = setTimeout(poll, 750);
    return () => { abort.abort(); clearTimeout(timer); };
  }, [active]);

  async function perform(name, work) {
    setError('');
    setAction(name);
    try { await work(); }
    catch (failure) { setError(failure.message); }
    finally { setAction(''); }
  }

  function openRun(next) {
    if (next && !isPortrait(next)) throw new Error('Choose a portrait calibration or final series.');
    onResult(null);
    setRun(next);
    setError('');
    setLookup('');
    setCancelling(false);
    if (next) setHistory(list => [next, ...list.filter(item => item.id !== next.id)]);
  }

  function loadRun(id) {
    perform('Opening series', async () => openRun(await getRecipeRun(id)));
  }

  function renderFinal() {
    perform('Combining final photos', async () => {
      const task = new AbortController();
      renderTask.current = task;
      const result = await unpackPortrait(await renderPortraitRun(run.id, task.signal));
      if (!task.signal.aborted) onResult(result);
    });
  }

  return <section className="hp-capture" aria-label="Calibrated camera capture">
    <div className="hp-between">
      <h2>Focus stacking &amp; HDR</h2>
      <button type="button" className="btn" disabled={busy} onClick={onBack}>Use existing photos</button>
    </div>
    {!run && <>
      <p>Measure the setup with test photos, then take a short series for the portrait.
        The person only needs to hold their expression during the final series.</p>
      <Calibration cameras={cameras} perform={perform} busy={busy} openRun={openRun} />
      <form className="hp-capture-form" onSubmit={event => {
        event.preventDefault();
        loadRun(lookup.trim());
      }}>
        <fieldset className="card" disabled={busy}>
          <legend>Resume a saved series</legend>
          {history.length > 0 && <label>Recent series
            <select value={history.some(item => item.id === lookup) ? lookup : ''}
              onChange={event => setLookup(event.target.value)}>
              <option value="">Select a series</option>
              {history.map(item => <option key={item.id} value={item.id}>
                {stage(item)} · {cameraName(item.cameraId)} · {new Date(item.startedAt).toLocaleString()} · {status(item)}
              </option>)}
            </select>
          </label>}
          <label>Calibration or final run ID<input type="text" value={lookup}
            onChange={event => setLookup(event.target.value)} /></label>
          <button type="submit" className="btn" disabled={!lookup.trim()}>Open series</button>
        </fieldset>
      </form>
    </>}
    {run && <>
      <div className="card hp-progress">
        <h3>{stage(run)} · {cameraName(run.cameraId)}</h3>
        <small>Run ID {run.id}</small>
        <p role="status">{status(run)} · {run.completedFrames} originals saved
          {run.windowMillis != null && run.portraitPhase === 'FINAL' && <> · {run.windowMillis} ms between first and last shutter commands</>}</p>
        {run.failureCode && <p role="alert">{issues[run.failureCode] || 'Check the camera before retrying.'}</p>}
        <div className="card-actions">
          {active ? <button type="button" className="btn" disabled={Boolean(action || cancelling)}
            onClick={() => perform('Requesting cancellation', async () => {
              await cancelRecipeRun(run.id);
              setCancelling(true);
            })}>{cancelling ? 'Cancellation requested' : 'Cancel series'}</button>
            : <>
              {run.portraitPhase === 'FINAL' && run.status === 'COMPLETED' &&
                <button type="button" className="btn btn-primary" disabled={busy} onClick={renderFinal}>Render final portrait</button>}
              {run.portraitPhase === 'FINAL' && run.calibrationId &&
                <button type="button" className="btn" disabled={busy} onClick={() => loadRun(run.calibrationId)}>Reuse calibration</button>}
              <button type="button" className="btn" disabled={busy} onClick={() => openRun(null)}>Return to setup</button>
            </>}
        </div>
      </div>
      {run.portraitPhase === 'CALIBRATION' && run.status === 'COMPLETED' &&
        <FinalPlan key={run.id} run={run} busy={busy} perform={perform} openRun={openRun} />}
    </>}
    {action && <p role="status">{action}…</p>}
    {(error || pollError) && <p role="alert">{error || pollError}</p>}
    {children}
  </section>;
}
