import { Link, useParams } from 'react-router-dom';
import RawFrameBrowser from '../components/RawFrameBrowser';

export default function RawOriginal() {
  const { id, runId, frameId } = useParams();
  const source = id ? `/imports/${encodeURIComponent(id)}/raw-frames`
    : `/capture-recipes/runs/${encodeURIComponent(runId)}/frames/${encodeURIComponent(frameId)}/raw-frames`;
  return <div className="page">
    <Link to={id ? '/imports' : '/capture-recipes'}>{id ? 'Original imports' : 'Capture recipes'}</Link>
    <h1>RAW original</h1>
    <p>Inspect the retained original’s sensor frames. Exports keep the original container unchanged.</p>
    <RawFrameBrowser key={source} source={source} />
  </div>;
}
