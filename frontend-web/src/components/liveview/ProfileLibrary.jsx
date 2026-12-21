import { useState } from 'react';
import { request } from '../../api/auth';
import IsoChart from './IsoChart';

function group(row) {
  return JSON.stringify([row.body,row.metrics.model,row.metrics.bits,row.aperture,row.zoom,row.focalMm]);
}

function quality(row) {
  if (!row.checks) return 'Fit only · no independent checks';
  return row.maximum <= .08 && row.error <= .04 ? 'High agreement' : 'Within tolerance';
}

const percent = n => n == null ? '—' : (n*100).toFixed(2) + '%';

export default function ProfileLibrary({id,disabled}) {
  const [rows,setRows] = useState(null);
  const [selected,setSelected] = useState('');
  const [error,setError] = useState('');
  const [busy,setBusy] = useState(false);
  const [pending,setPending] = useState(null);
  const [files,setFiles] = useState(null);

  async function load(operation,version) {
    setBusy(true);
    setError('');
    setFiles(null);
    setPending(null);
    try {
      const result = await request('/cameras/' + encodeURIComponent(id) + '/calibration/' + operation,
        {method:'POST',body:JSON.stringify({version})});
      if (operation === 'download') setFiles({version,...result});
      else setRows(result);
    } catch (e) { setError(e.message); }
    finally { setBusy(false); }
  }

  const groups = new Map((rows ?? []).map(r => [group(r),r]));
  const key = groups.has(selected) ? selected : groups.keys().next().value;
  const history = (rows ?? []).filter(r => group(r) === key);
  const active = history.filter(r => r.active);
  return <section className="calibration-library" aria-label="Calibration library">
    <button type="button" disabled={busy || disabled} onClick={() => load('library')}>
      {rows ? 'Refresh profiles' : 'Calibration library'}</button>
    {rows && <button type="button" onClick={() => setRows(null)} disabled={busy}>Close library</button>}
    {error && <p role="alert">{error}</p>}
    {rows?.length === 0 && <p>No server profiles for this camera.</p>}
    {!!history.length && <>
      <label>Camera and lens setup <select value={key} onChange={event => {
        setSelected(event.target.value);
        setPending(null);
        setFiles(null);
      }}>
        {[...groups].map(([value,r]) => <option key={value} value={value}>
          {r.metrics.model} · {r.body.slice(0,8)} · {r.metrics.bits} bit · f/{r.aperture}
          {r.zoom != null && ' · zoom ' + r.zoom}{r.focalMm > 0 && ' · ' + r.focalMm + ' mm'}
        </option>)}
      </select></label>
      <IsoChart rows={active}/>
      <h3>Profile history</h3>
      <small>Compare control errors as fractions of saturation. Δ EV compares the weakest channel with the active version at this ISO.</small>
      <table><thead><tr><th>ISO</th><th>Measured</th><th>Range</th><th>Δ EV</th><th>Fit RMSE</th>
        <th>Control RMSE / peak</th><th>Quality</th><th>Actions</th></tr></thead>
        <tbody>{history.map(row => {
          const reference = active.find(r => r.iso === row.iso);
          const range = Math.min(...row.metrics.range);
          return <tr key={row.version}><td>{row.iso}{row.active && ' · active'}</td>
            <td>{new Date(row.measured).toLocaleString()}</td>
            <td>{range.toFixed(2)} EV</td>
            <td>{reference && !row.active ? (range-Math.min(...reference.metrics.range)).toFixed(2) : '—'}</td>
            <td>{percent(row.metrics.fitError)}</td><td>{percent(row.error)} / {percent(row.maximum)}</td>
            <td>{quality(row)}</td>
            <td><button type="button" disabled={busy} onClick={() => load('download',row.version)}>Export</button>
              {files?.version === row.version && ['live','sensor'].map(name =>
                <a key={name} download={name+'-'+row.iso+'-'+row.measured+'.json'}
                  href={'data:application/json,'+encodeURIComponent(files[name])}> {name}.json </a>)}
              {!row.active && (pending === row.version ? <>
                <button type="button" disabled={busy || disabled} onClick={() => load('restore',row.version)}>Confirm restore</button>
                <button type="button" onClick={() => setPending(null)}>Cancel</button></> :
                <button type="button" disabled={busy || disabled} onClick={() => setPending(row.version)}>Restore</button>)}</td>
          </tr>;
        })}</tbody></table>
    </>}
  </section>;
}
