import { useEffect, useRef, useState } from 'react';
import { request } from '../../api/auth';
import { parseProfile } from './rawProfile';

function post(id, operation, token, step) {
  return request('/cameras/' + encodeURIComponent(id) + '/calibration/' + operation, {
    method:'POST', body:JSON.stringify({token,step})
  });
}

function download(name, text) {
  return <a download={name} href={'data:application/json;charset=utf-8,' + encodeURIComponent(text)}>{name}</a>;
}

export default function CalibrationWizard({id, pause, apply}) {
  const [plan,setPlan] = useState(null);
  const [rows,setRows] = useState([]);
  const [options,setOptions] = useState(null);
  const [apertures,setApertures] = useState([]);
  const [positions,setPositions] = useState('');
  const [adaptive,setAdaptive] = useState(false);
  const [all,setAll] = useState(false);
  const [completed,setCompleted] = useState([]);
  const [position,setPosition] = useState(0);
  const [error,setError] = useState('');
  const [busy,setBusy] = useState(false);
  const [stopping,setStopping] = useState(false);
  const current = useRef(null);

  useEffect(() => () => {
    const run = current.current;
    current.current = null;
    if (run?.token) post(id,'cancel',run.token,0).catch(() => {});
  },[id]);

  function finish() {
    current.current = null;
    setBusy(false);
    setStopping(false);
    setPlan(null);
    pause(false);
  }

  async function readLens() {
    pause(true);
    setBusy(true);
    setError('');
    try {
      const lens = await post(id,'options');
      setOptions(lens);
      setApertures([]);
      setPositions('');
    } catch (e) {
      setError(e.message);
    } finally {
      pause(false);
      setBusy(false);
    }
  }

  async function prepare() {
    if (current.current) return;
    const run = {};
    current.current = run;
    setError('');
    setCompleted([]);
    setPosition(0);
    setRows([]);
    setBusy(true);
    pause(true);
    try {
      const zoom = positions.trim() ? positions.trim().split(/[, ]+/).map(Number) : [];
      if (zoom.some(v => !Number.isSafeInteger(v) || v < 0)) throw Error('Enter integer zoom positions');
      const next = adaptive || apertures.length || zoom.length
        ? await request('/cameras/' + encodeURIComponent(id) + '/calibration/plan-selected', {
          method:'POST', body:JSON.stringify({all,adaptive,apertures,positions:zoom})
        })
        : await post(id,all ? 'plan-all' : 'plan');
      if (current.current !== run) {
        await post(id,'cancel',next.token,0);
        return;
      }
      run.token = next.token;
      setPlan(next);
      setBusy(false);
    } catch (e) {
      if (current.current !== run) return;
      setError(e.message);
      finish();
    }
  }

  function cancel() {
    const run = current.current;
    if (!run) return;
    run.stop = true;
    post(id,'cancel',run.token,0).catch(() => {});
    if (busy) setStopping(true);
    else finish();
  }

  async function start() {
    const run = current.current;
    if (!run || run.running) return;
    run.running = true;
    setBusy(true);
    try {
      let step = position;
      while (step < plan.steps.length) {
        const {iso,dark,aperture,zoom,control} = plan.steps[step];
        const pair = await post(id,'pair',run.token,step);
        if (current.current !== run) return;
        const {profiles: result,rejection,next,...row} = pair;
        if (!Number.isInteger(next) || next <= step || next > plan.steps.length) throw Error('Invalid step');
        setRows(old => [...old,{...row,iso,aperture,zoom,control}]);
        if (result || rejection) {
          setCompleted(old => [...old,{iso,result,rejection,aperture,zoom}]);
          if (result && iso === plan.iso) apply(parseProfile(result.live,id));
        }
        step = next;
        setPosition(step);
        if (run.stop || step === plan.steps.length) return finish();
        if (dark && !plan.steps[step].dark) {
          run.running = false;
          setBusy(false);
          return;
        }
      }
    } catch (e) {
      if (current.current !== run) return;
      if (!run.stop) setError(e.message);
      finish();
    }
  }

  const total = plan?.steps.length;
  const pending = plan?.steps[position];
  return <fieldset className="calibration-wizard">
    <legend>RAW calibration assistant</legend>
    {!plan && <>
      <small>Use M, CR3, fixed ISO, aperture, focus, white balance and picture style. Enable exposure simulation.
        Fill the frame with an evenly lit neutral target. Close other camera feeds.</small>
      <label><input type="checkbox" checked={all} disabled={busy} onChange={e => setAll(e.target.checked)}/>
        All advertised manual ISO values</label>
      <label><input type="checkbox" checked={adaptive} disabled={busy} onChange={e => setAdaptive(e.target.checked)}/>
        Adaptive repeat with Regelsuche</label>
      <button type="button" disabled={busy} onClick={readLens}>Read lens settings</button>
      {options && <details open><summary>Lens sweep</summary>
        <small>Leave blank to keep the current setup. USB lists candidate apertures. Check your lens limits.</small>
        <div className="calibration-apertures">{[...options.apertures].sort((a,b) => a-b).map(a =>
          <label key={a}><input type="checkbox" checked={apertures.includes(a)} onChange={e =>
            setApertures(old => e.target.checked ? [...old,a] : old.filter(v => v !== a))}/> f/{a}</label>)}</div>
        {Object.entries(options.focalLengths ?? {}).map(([position,mm]) => <button key={position} type="button"
          onClick={() => setPositions(old => [...new Set([...old.split(/[, ]+/).filter(Boolean),position])].join(', '))}>
          Add {mm} mm (position {position})</button>)}
        {options.zoom ? <label>Optical zoom positions ({options.zoom.min}–{options.zoom.max}, step {options.zoom.step})
          <input value={positions} placeholder={String(options.zoom.value)} onChange={e => setPositions(e.target.value)}/>
          <small>Separate positions with commas. Keep the motorized lens unobstructed, including during dark frames.</small>
        </label> : <small>No remote optical zoom. Set focal length manually and use a separate camera profile.</small>}
      </details>}
      <button type="button" disabled={busy} onClick={prepare}>{busy ? 'Reading camera…' : 'Plan calibration'}</button>
    </>}
    {plan && <>
      <span>ISO {plan.isos.join(', ')} · {plan.steps.filter(s => s.dark).length} setups · up to {total*2} exposures</span>
      <small>Each pair restores lens settings, ISO {plan.iso} and {plan.original} s. Keep this page open.
        Includes three independent control pairs per setup. Allow enough storage and battery for the entire sweep.</small>
      <progress aria-label="Calibration progress" max={total} value={position}/>
      <span role="status">{position} / {total} steps {busy && pending && (stopping ? '· Stopping after this pair' :
        '· ISO ' + pending.iso + ' · f/' + pending.aperture + ' · ' +
        (pending.dark ? 'Dark' : pending.control >= 0 ? 'Control ' + (pending.control+1) : pending.speed + ' s'))}</span>
      {!busy && <button type="button" onClick={start}>{pending?.dark ?
        'Lens covered — capture dark pairs' : 'Lens uncovered — run all flat pairs'}</button>}
      <button type="button" onClick={cancel} disabled={stopping}>{busy ? 'Stop after pair' : 'Cancel series'}</button>
    </>}
    {error && <p role="alert">{error} Check the camera and lighting before restarting.</p>}
    {completed.map(({iso,result,rejection,aperture,zoom}) => <div key={[iso,aperture,zoom].join('-')}>
      {aperture && <small>f/{aperture} {zoom != null && ' · zoom ' + zoom} {result?.quality?.focalMm > 0 && ' · ' + result.quality.focalMm + ' mm'}</small>}
      {result ? <><strong>ISO {iso} saved on server</strong><br/>
        {result.quality && <small>Control RMSE {(result.quality.rmse*100).toFixed(2)}% · worst {(result.quality.maximum*100).toFixed(2)}%<br/></small>}
        {download('sensor-' + iso + '.json',result.sensor)} · {download('live-' + iso + '.json',result.live)}</>
        : <span role="alert">ISO {iso} skipped · {rejection}</span>}
    </div>)}
    {rows.length > 0 && <details><summary>Capture log ({rows.length} pairs)</summary>
      <ol>{rows.map(({iso,shutter,first,second,preview,aperture,zoom,control},i) =>
        <li key={i}>ISO {iso} · f/{aperture} {zoom != null && ' · zoom ' + zoom} {control >= 0 && ' · control'} · {shutter} s · {preview ?
          <a download={'live-' + i + (preview.startsWith('iVBOR') ? '.png' : '.jpg')}
            href={'data:image/' + (preview.startsWith('iVBOR') ? 'png' : 'jpeg') + ';base64,' + preview}>Live frame</a> : 'Dark'}
          {' → '}{first} · {second}</li>)}</ol>
    </details>}
  </fieldset>;
}
