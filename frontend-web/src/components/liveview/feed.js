import { deliveredRate } from './geometry';
import { authenticatedFetch } from '../../api/auth';

export function previewConnection(id, session) {
  // randomUUID is restricted to secure contexts. getRandomValues also works on local LAN hosts.
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, b => b.toString(16).padStart(2, '0')).join('');
  const viewer = [hex.slice(0,8),hex.slice(8,12),hex.slice(12,16),hex.slice(16,20),hex.slice(20)].join('-');
  const path = session ? '/obs/frames/' + encodeURIComponent(id) : '/cameras/' + encodeURIComponent(id) + '/preview';
  function send(method, after, signal) {
    const query = new URLSearchParams({viewer, after});
    const options = { method, signal, cache:'no-store', redirect:'error',
      headers: session ? { [session.header]:session.token } : { 'X-Requested-With':'XMLHttpRequest' } };
    return session ? fetch(path + '?' + query, { ...options, credentials:'same-origin' })
      : authenticatedFetch(path + '?' + query, options);
  }
  return { read:(after,signal) => send('POST',after,signal), detach:() => send('DELETE','').catch(() => {}) };
}

/** Sequential poll/decode/present. The next request waits for the current image to reach the stage. */
export function startFeed({ image, read, detach, update }) {
  const life = new AbortController();
  let stopped = false, denied = false, timer, animation, staleTimer;
  let url, pending, sequence = '', times = [];
  let metrics = { width:0, height:0, fps:null };

  function clearImages() {
    clearTimeout(staleTimer);
    image.removeAttribute('src');
    if (pending) URL.revokeObjectURL(pending);
    if (url) URL.revokeObjectURL(url);
    pending = url = undefined;
    sequence = '';
    times = [];
    metrics = {width:0,height:0,fps:null};
  }
  function state(value) {
    if (!stopped) update({ ...metrics, state:value });
  }
  async function poll() {
    let delay = 100;
    try {
      const signal = AbortSignal.any([life.signal, AbortSignal.timeout(8000)]);
      const response = await read(sequence, signal);
      if (stopped) return;
      if ([401,403].includes(response.status)) {
        denied = true;
        clearImages();
        state('auth');
        return;
      }
      const status = response.headers.get('X-Preview-State');
      if (response.status === 204 || (response.status === 200 && sequence && response.headers.get('X-Frame-Sequence') === sequence)) {
        metrics.fps = deliveredRate(times, performance.now());
        state(metrics.fps === 0 ? 'stale' : 'live');
      } else if (response.status === 200) {
        const next = response.headers.get('X-Frame-Sequence');
        const type = response.headers.get('Content-Type');
        if (!next || !['image/jpeg','image/png'].includes(type)) throw new Error('Invalid preview');
        const blob = await response.blob();
        if (stopped) return;
        if (!blob.size || blob.size > 8 * 1024 * 1024) throw new Error('Invalid image size');
        pending = URL.createObjectURL(blob);
        image.src = pending;
        await image.decode();
        if (stopped) return;
        await new Promise(resolve => { animation = requestAnimationFrame(resolve); });
        if (stopped) return;
        if (url) URL.revokeObjectURL(url);
        url = pending;
        pending = undefined;
        sequence = next;
        const now = performance.now();
        times = [...times.filter(t => now - t <= 3000), now];
        metrics = { width:image.naturalWidth, height:image.naturalHeight, fps:deliveredRate(times,now) };
        state('live');
        clearTimeout(staleTimer);
        staleTimer = setTimeout(() => { metrics.fps = 0; state('stale'); }, 2000);
      } else {
        const value = ['stale','waiting','busy','unsupported','disconnected'].includes(status) ? status : 'disconnected';
        clearImages();
        state(value);
        if (value === 'unsupported' || response.status === 404) return;
        delay = value === 'waiting' ? 250 : 1000;
      }
    } catch {
      if (stopped) return;
      clearImages();
      state('disconnected');
      delay = 1000;
    }
    if (!stopped && !denied) timer = setTimeout(poll, delay);
  }
  state('waiting');
  void poll();
  return () => {
    stopped = true;
    life.abort();
    clearTimeout(timer);
    cancelAnimationFrame(animation);
    clearImages();
    if (!denied) detach();
  };
}
