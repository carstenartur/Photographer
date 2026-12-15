import { useEffect, useState } from 'react';
import { requestBlob } from '../api/auth';
import { getAllJobs } from '../api/jobApi';

export default function Series() {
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
      const blob = await requestBlob('/analysis/burst', { method: 'POST', body });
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
      <h2>Reduce burst noise</h2>
      <p>Use 2–48 CR3 or RGB16 frames at the same focus and exposure. The first frame fixes alignment and motion.</p>
      <fieldset disabled={busy}>
        <label>Source <select value={jobId} onChange={event => { setJob(event.target.value); setResult(''); }}>
          <option value="">Upload files</option>
          {jobs.map(j => <option key={j.id} value={j.id}>{j.id} · {j.frames.length} frames</option>)}
        </select></label>
        {!jobId && <label> Frames <input type="file" multiple onChange={event => {
          setFiles(Array.from(event.target.files)); setResult('');
        }} /></label>}
        <p>{count} frames · default upload limit 50 MB. Use stored jobs for larger sets.</p>
        <button className="btn btn-primary" disabled={count < 2 || count > 48} onClick={processSeries}>
          {busy ? 'Processing…' : 'Reduce noise'}
        </button>
      </fieldset>
      {error && <p role="alert">{error}</p>}
      {result && <p><a download="series.png" href={result}>Download PNG</a>
        <img src={result} style={{ display: 'block', maxWidth: '100%' }} alt="Processed series" /></p>}
    </div>
  </div>;
}
