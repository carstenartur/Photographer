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
  const [profiles,setProfiles] = useState(null);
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
    setProfiles(null);
    setRows([]);
    setBusy(true);
    pause(true);
    try {
      const next = await post(id,'plan');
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
      for (let step = rows.length; step <= plan.levels.length; step++) {
        const pair = await post(id,'pair',run.token,step);
        if (current.current !== run) return;
        const {profiles: result,...row} = pair;
        setRows(old => [...old,row]);
        if (run.stop) return finish();
        if (step === 0) {
          run.running = false;
          setBusy(false);
          return;
        }
        if (step === plan.levels.length) {
          const profile = parseProfile(result.live,id);
          apply(profile);
          setProfiles(result);
          finish();
          return;
        }
      }
    } catch (e) {
      if (current.current !== run) return;
      if (!run.stop) setError(e.message);
      finish();
    }
  }

  const total = plan && plan.levels.length + 1;
  return <fieldset className="calibration-wizard">
    <legend>RAW calibration assistant</legend>
    {!plan && <>
      <small>Use M, CR3, fixed ISO, aperture, focus, white balance and picture style. Enable exposure simulation.
        Fill the frame with an evenly lit neutral target. Close other camera feeds.</small>
      <button type="button" disabled={busy} onClick={prepare}>{busy ? 'Reading camera…' : 'Plan calibration'}</button>
    </>}
    {plan && <>
      <span>ISO {plan.iso} · f/{plan.aperture} · {total*2} exposures · {plan.levels[0]} to {plan.levels.at(-1)} s</span>
      <small>After each pair the shutter returns to {plan.original} s. Keep this page open.</small>
      <progress aria-label="Completed pairs" max={total} value={rows.length}/>
      <span role="status">{rows.length} / {total} pairs {busy && (stopping ? '· Stopping after this pair' :
        rows.length ? '· Measuring ' + plan.levels[rows.length-1] + ' s' : '· Measuring darkness')}</span>
      {!busy && <button type="button" onClick={start}>{rows.length ?
        'Lens uncovered — run all flat pairs' : 'Lens covered — capture dark pair'}</button>}
      <button type="button" onClick={cancel} disabled={stopping}>{busy ? 'Stop after pair' : 'Cancel series'}</button>
    </>}
    {error && <p role="alert">{error} No new profile applied. Check the camera and lighting before restarting.</p>}
    {profiles && <><strong role="status">RAW zebra enabled</strong>
      <span>Save profiles before leaving. {download('sensor.json',profiles.sensor)} · {download('live.json',profiles.live)}</span></>}
    {rows.length > 0 && <details><summary>Capture log ({rows.length} pairs)</summary>
      <ol>{rows.map(({shutter,first,second,preview},i) =>
        <li key={i}>{shutter} s · {preview ?
          <a download={'live-' + i + (preview.startsWith('iVBOR') ? '.png' : '.jpg')}
            href={'data:image/' + (preview.startsWith('iVBOR') ? 'png' : 'jpeg') + ';base64,' + preview}>Live frame</a> : 'Dark'}
          {' → '}{first} · {second}</li>)}</ol>
    </details>}
  </fieldset>;
}
