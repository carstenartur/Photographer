import { useRef, useState } from 'react';
import { report, differences } from './capabilityReport';

export default function ReportComparison({ snapshot }) {
  const [mode, setMode] = useState('Unspecified');
  const [baseline, setBaseline] = useState(null);
  const [error,setError] = useState('');
  const version = useRef(0);
  const current = report(snapshot,mode);
  const rows = baseline ? differences(baseline,current) : [];
  function download() {
    const url = URL.createObjectURL(new Blob([JSON.stringify(current,null,2)],{type:'application/json'}));
    const a = document.createElement('a');
    a.href = url;
    a.download = 'camera-capabilities.json';
    a.click();
    setTimeout(() => URL.revokeObjectURL(url),1000);
  }
  async function compare(file) {
    const request = ++version.current;
    setError(''); setBaseline(null);
    if (!file) return;
    try {
      if (file.size > 2*1024*1024) throw Error();
      const data = JSON.parse(await file.text());
      if (data.schema !== current.schema) throw Error();
      if (request === version.current) setBaseline(report(data,data.mode));
    } catch {
      if (request === version.current) setError('Choose a valid Photographer camera report up to 2 MiB.');
    }
  }
  return <section>
    <h3>Compare camera modes</h3>
    <p>{current.transport} · {current.capabilities.length} entries. Mode is a manual label. Reports stay on this device.</p>
    <label>Shooting mode <select value={mode} onChange={e => setMode(e.target.value)}>
      {['Unspecified','Auto','P','Av','Tv','M','Movie','Playback'].map(m => <option key={m}>{m}</option>)}
    </select></label>{' '}
    <button className="btn" onClick={download}>Export JSON</button>{' '}
    <label>Compare with saved report <input type="file" accept=".json" onChange={e => void compare(e.target.files[0])}/></label>
    {error && <p role="alert">{error}</p>}
    {baseline && <>
      <p>Baseline · {baseline.model} · {baseline.firmwareVersion} · {baseline.transport} · {baseline.mode}</p>
      {['model','firmwareVersion','transport'].some(k => baseline[k] !== current[k]) &&
        <p role="status">Different model, firmware or transport. Changes cannot be attributed to shooting mode alone.</p>}
      {rows.length ? <div style={{overflowX:'auto'}}><table><thead><tr><th>Operation</th><th>Field</th><th>Saved</th><th>Current</th></tr></thead>
        <tbody>{rows.map(row => <tr key={JSON.stringify(row)}>{row.map((v,i) => <td key={i}>{v || '—'}</td>)}</tr>)}</tbody></table></div>
        : <p>No capability differences.</p>}
    </>}
  </section>;
}
