import { useEffect, useState } from 'react';
import { request } from '../../api/auth';
import { parseProfile } from './rawProfile';

export function useCalibration(id, enabled) {
  const [match, setMatch] = useState(null);
  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    let timer;
    async function read() {
      let next = null;
      try {
        const data = await request('/cameras/' + encodeURIComponent(id) + '/calibration/current', {
          method:'POST', cache:'no-store', signal:AbortSignal.any([controller.signal,AbortSignal.timeout(2500)])
        });
        if (data.profiles) {
          const profile = parseProfile(data.profiles.live,id);
          if (profile.iso === data.iso && profile.aperture === data.aperture) {
            next = {id,profile:{...profile,controlError:data.profiles.quality?.maximum},files:data.profiles};
          }
        }
      } catch {
        // Never keep a stale automatic profile if the exposure cannot be checked.
      }
      if (!controller.signal.aborted) {
        setMatch(next);
        timer = setTimeout(read,1000);
      }
    }
    void read();
    return () => {
      controller.abort();
      clearTimeout(timer);
      setMatch(null);
    };
  },[id,enabled]);
  return enabled && match?.id === id ? match : null;
}
