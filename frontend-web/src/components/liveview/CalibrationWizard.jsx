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
      const next = await post(id,all ? 'plan-all' : 'plan');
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
        const {iso,dark} = plan.steps[step];
        const pair = await post(id,'pair',run.token,step);
        if (current.current !== run) return;
        const {profiles: result,rejection,next,...row} = pair;
        if (!Number.isInteger(next) || next <= step || next > plan.steps.length) throw Error('Invalid step');
        setRows(old => [...old,{...row,iso}]);
        if (result || rejection) {
          setCompleted(old => [...old,{iso,result,rejection}]);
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
      <button type="button" disabled={busy} onClick={prepare}>{busy ? 'Reading camera…' : 'Plan calibration'}</button>
    </>}
    {plan && <>
      <span>ISO {plan.isos.join(', ')} · f/{plan.aperture} · up to {total*2} exposures</span>
      <small>Each pair restores ISO {plan.iso} and {plan.original} s. Keep this page open.
        Allow enough storage and battery for the entire sweep.</small>
      <progress aria-label="Calibration progress" max={total} value={position}/>
      <span role="status">{position} / {total} steps {busy && pending && (stopping ? '· Stopping after this pair' :
        '· ISO ' + pending.iso + ' · ' + (pending.dark ? 'Dark' : pending.speed + ' s'))}</span>
      {!busy && <button type="button" onClick={start}>{pending?.dark ?
        'Lens covered — capture dark pairs' : 'Lens uncovered — run all flat pairs'}</button>}
      <button type="button" onClick={cancel} disabled={stopping}>{busy ? 'Stop after pair' : 'Cancel series'}</button>
    </>}
    {error && <p role="alert">{error} Check the camera and lighting before restarting.</p>}
    {completed.map(({iso,result,rejection}) => <div key={iso}>
      {result ? <><strong>ISO {iso} saved on server</strong><br/>
        {download('sensor-' + iso + '.json',result.sensor)} · {download('live-' + iso + '.json',result.live)}</>
        : <span role="alert">ISO {iso} skipped · {rejection}</span>}
    </div>)}
    {rows.length > 0 && <details><summary>Capture log ({rows.length} pairs)</summary>
      <ol>{rows.map(({iso,shutter,first,second,preview},i) =>
        <li key={i}>ISO {iso} · {shutter} s · {preview ?
          <a download={'live-' + i + (preview.startsWith('iVBOR') ? '.png' : '.jpg')}
            href={'data:image/' + (preview.startsWith('iVBOR') ? 'png' : 'jpeg') + ';base64,' + preview}>Live frame</a> : 'Dark'}
          {' → '}{first} · {second}</li>)}</ol>
    </details>}
  </fieldset>;
}
