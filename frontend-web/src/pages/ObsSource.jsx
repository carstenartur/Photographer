import { useCallback, useEffect, useState } from 'react';
import { useLocation } from 'react-router-dom';
import PreviewStage from '../components/liveview/PreviewStage';
import { obsCameras } from '../components/liveview/geometry';

export default function ObsSource() {
  const {search} = useLocation();
  const ids = obsCameras(search);
  const [session,setSession] = useState(null);
  const [status,setStatus] = useState('waiting');
  const denied = useCallback(() => setStatus('auth'),[]);
  useEffect(() => {
    const controller = new AbortController();
    async function open() {
      try {
        const response = await fetch('/obs/session',{ credentials:'same-origin', cache:'no-store',
          redirect:'error', signal:controller.signal });
        if (response.status === 401 || response.status === 403) { denied(); return; }
        if (!response.ok) throw new Error();
        const value = await response.json();
        if (!controller.signal.aborted) { setSession(value); setStatus('ready'); }
      } catch {
        if (!controller.signal.aborted) setStatus('error');
      }
    }
    void open();
    return () => controller.abort();
  },[denied]);
  return <main className={'obs-source obs-count-' + ids.length}>
    {!ids.length ? <span>Specify one to four camera profile IDs using ?camera=…</span> :
      status === 'auth' ? <a href={'/obs' + search}>Sign in to resume preview</a> :
      status === 'error' ? <a href={'/obs' + search}>Reconnect to Photographer</a> :
      status === 'waiting' ? <span>Connecting…</span> :
      ids.map(id => <PreviewStage key={id} id={id} session={session} onDenied={denied}/>)}
  </main>;
}
