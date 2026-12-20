import { useEffect, useState } from 'react';
import { requestBlob } from '../api/auth';
import { getAllJobs } from '../api/jobApi';

export default function Series() {
  const [mode, setMode] = useState('BURST');
  const [calibration, setCalibration] = useState('');
  const metric = mode === 'METRIC';
  const [plane, setPlane] = useState(1);
  const [jobs, setJobs] = useState([]);
  const [jobId, setJob] = useState('');
  const [files, setFiles] = useState([]);
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState('');
  const [error, setError] = useState('');
  const count = jobId ? jobs.find(j => j.id === jobId)?.frames.length : files.length;
  useEffect(() => {
    getAllJobs().then(list => setJobs(list.filter(j => j.status === 'COMPLETED'
      && j.frames?.length >= 2 && j.frames.length <= 48)))
      .catch(() => setError('Stored jobs unavailable. You can still upload files.'));
  }, []);
  useEffect(() => () => { if (result) URL.revokeObjectURL(result); }, [result]);

  async function processSeries() {
    setBusy(true);
    setError('');
    setResult('');
    try {
      const body = new FormData();
      if (jobId) body.append('jobId', jobId);
      else files.forEach(file => body.append('frames', file));
      body.append('mode', metric ? 'DEPTH' : mode);
      if (metric) {
        const profile = JSON.parse(calibration);
        if (!Number.isFinite(profile.planeError) || !Number.isFinite(profile.calibration?.errorMetres)
            || profile.calibration?.metres?.length !== count || !profile.captureProfile
            || profile.captureProfile !== profile.calibration.profile) {
          throw new Error('Check measured errors, matching profile IDs and one distance per frame.');
        }
        body.append('metric', new Blob([calibration], {type:'application/json'}), 'profile.json');
      }
      if (mode === 'REFOCUS') body.append('plane', String(plane));
      const blob = await requestBlob('/analysis/series', { method: 'POST', body });
      setResult(URL.createObjectURL(blob));
    } catch (failure) {
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <div className="page">
    <h1>Image series</h1>
    <div className="card">
      <label>Operation <select value={mode} disabled={busy} onChange={event => {
        setMode(event.target.value); setResult('');
      }}>
        <option value="BURST">Reduce burst noise</option>
        <option value="DEPTH">Relative depth map</option>
        <option value="METRIC">Calibrated depth (metres)</option>
        <option value="CONFIDENCE">Focus confidence</option>
        <option value="REFOCUS">Refocus</option>
      </select></label>
      {metric ? <p>Use a measured calibration for this exact camera, lens, zoom and sweep. The profile match is user supplied. Out-of-range and weak evidence produce NaN. Noise can still cause false peaks. The limits reflect your supplied errors only.</p>
        : mode === 'BURST'
        ? <p>Use 2–48 CR3 or RGB16 frames at the same focus and exposure. The first frame fixes alignment and motion.</p>
        : <p>Use an aligned focus sweep in capture order. Dark to light follows the frame order. Black marks unknown depth.</p>}
      <fieldset disabled={busy}>
        <label>Source <select value={jobId} onChange={event => { setJob(event.target.value); setFiles([]); setPlane(1); setResult(''); }}>
          <option value="">Upload files</option>
          {jobs.map(j => <option key={j.id} value={j.id}>{j.id} · {j.frames.length} frames</option>)}
        </select></label>
        {!jobId && <label> Frames <input type="file" multiple onChange={event => {
          setFiles(Array.from(event.target.files)); setPlane(1); setResult('');
        }} /></label>}
        <p>{count} frames · default upload limit 50 MB. Use stored jobs for larger sets.</p>
        {metric && <label>Calibration JSON
          <textarea rows={5} value={calibration} onChange={event => { setCalibration(event.target.value); setResult(''); }}
            placeholder={'{"captureProfile":"ID","planeError":0.25,"calibration":{"profile":"ID","metres":[1,2,3],"errorMetres":0.02}}'} />
          Use one distance in metres per frame. Enter measured plane error in steps and calibration error in metres.
        </label>}
        {mode === 'REFOCUS'  && count >= 2 && <label>Focus frame {plane} of {count}
          <input type="range" min="1" max={count} value={plane} onChange={event => {
            setPlane(Number(event.target.value)); setResult('');
          }} />
          {!jobId && files[plane - 1]?.name}
        </label>}
        <button className="btn btn-primary" disabled={count < 2 || count > 48} onClick={processSeries}>
          {busy ? 'Processing…' : 'Process series'}
        </button>
      </fieldset>
      {error && <p role="alert">{error}</p>}
      {result && metric && <a download="depth.csv.gz" href={result}>Download metric map (CSV.gz)</a>}
      {result && !metric && <p><a download="series.png" href={result}>Download PNG</a>
        <img src={result} style={{ display: 'block', maxWidth: '100%' }} alt="Processed series" /></p>}
    </div>
  </div>;
}
