import ReportComparison from './ReportComparison';
import { useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { getCameraCapabilities } from '../api/cameraApi';

const labels = { ADVERTISED_ONLY: 'Advertised code (untested)', AVAILABLE: 'Available', UNSUPPORTED: 'Not advertised',
  TEMPORARILY_UNAVAILABLE: 'Temporarily unavailable', ADVERTISED_NOT_IMPLEMENTED: 'Advertised, not implemented',
  METHOD_METADATA_UNKNOWN: 'Methods not reported by camera' };

export default function CameraDiagnostics() {
  const { id } = useParams();
  return <Diagnostics key={id} id={id}/>;
}

function Diagnostics({ id }) {
  const [snapshot, setSnapshot] = useState(null);
  const [error, setError] = useState('');
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    getCameraCapabilities(id, { signal: controller.signal }).then((value) => {
      if (!controller.signal.aborted) { setSnapshot(value); setError(''); }
    }).catch((failure) => { if (!controller.signal.aborted) setError(failure.message); });
    return () => controller.abort();
  }, [id, attempt]);
  return <div className="page">
    <Link to="/cameras">Cameras</Link>
    <div className="page-header"><h1>Camera capabilities</h1><button className="btn" onClick={() => setAttempt((value) => value + 1)}>Refresh capabilities</button></div>
    <p>Capabilities describe what this camera advertises and what the application implements. Physical model, firmware and connection testing remain separate. Stop live view or another active workflow before refreshing.</p>
    {error && <p role="alert" className="error">{error}</p>}
    {!snapshot && !error && <p role="status">Reading camera capabilities…</p>}
    {snapshot && !error && <section className="form-card">
      <h2>{snapshot.model}</h2><p>Firmware: {snapshot.firmwareVersion}</p>
      <ReportComparison key={id} snapshot={snapshot}/>
      {snapshot.lens && <p>Lens: {snapshot.lens.mounted ? snapshot.lens.name || 'Mounted' : 'Not mounted'}</p>}
      {!snapshot.catalogAvailable && !snapshot.capabilities.length && <p>This transport does not expose a detailed CCAPI catalog. Its ordinary control, original import and recipe pages report their own supported operations.</p>}
      <div style={{ overflowX: 'auto' }}><table><thead><tr><th>Operation</th><th>Availability</th><th>Required methods</th><th>Advertised methods</th><th>Condition</th></tr></thead><tbody>
        {snapshot.capabilities.map((capability) => <tr key={capability.id}>
          <td>{capability.id}</td><td>{labels[capability.availability] || capability.availability}</td>
          <td>{capability.requiredMethods.join(', ') || '—'}</td><td>{capability.availability === 'ADVERTISED_ONLY' ? '—' : capability.methodMetadataKnown ? capability.advertisedMethods.join(', ') || 'None' : 'Unknown'}</td><td>{capability.condition || '—'}</td>
        </tr>)}
      </tbody></table></div>
      <p>Original import requires bounded media access. EV recipes additionally verify the present shooting mode and allowed values before capture. Multiple Canon USB profiles currently address the first physical USB camera.</p>
      <Link className="btn" to={`/cameras/${encodeURIComponent(id)}/imports`}>Browse camera originals</Link>{' '}
      <Link className="btn" to={`/capture-recipes?camera=${encodeURIComponent(id)}`}>Check recipe capabilities</Link>
    </section>}
  </div>;
}
