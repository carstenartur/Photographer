export function parseProfile(text,id) {
  const p = JSON.parse(text);
  const channel = a => Array.isArray(a) && a.length === 256 && a[0] <= .15 && a[255] >= .95 &&
    a.every((v,i) => Number.isFinite(v) && v >= 0 && v <= 1 && (!i || v >= a[i-1]));
  if (p?.schema !== 'photographer.live/1' || p.cameraId !== id ||
      typeof p.model !== 'string' || !p.model.trim() || !Number.isInteger(p.iso) || p.iso <= 0 ||
      !Number.isFinite(p.aperture) || p.aperture <= 0 ||
      !Array.isArray(p.curves) || p.curves.length !== 3 || !p.curves.every(channel) ||
      !Array.isArray(p.errors) || p.errors.length !== 3 ||
      !p.errors.every(v => Number.isFinite(v) && v >= 0 && v <= .08)) {
    throw Error('Invalid calibration or wrong camera profile');
  }
  return p;
}

export function rawZebra(frame, curves, threshold) {
  const {data,width} = frame;
  let count = 0;
  for (let j = 0; j < data.length; j += 4) {
    const signal = Math.max(curves[0][data[j]], curves[1][data[j+1]], curves[2][data[j+2]]);
    data[j+3] = 0;
    if (signal >= threshold) {
      count++;
      const i = j/4;
      if ((i%width + Math.floor(i/width))%10 < 5) {
        data[j] = 255; data[j+1] = 180; data[j+2] = 0; data[j+3] = 230;
      }
    }
  }
  return count * 4 / data.length;
}

// Estimate an exposure correction from a neutral-target calibration. A clipped preview
// provides no upper bound, so request a smaller exposure and sample again.
export function ettr(data,profile,target) {
  let peak = 0;
  let clipped = false;
  const [red,green,blue] = profile.curves;
  for (let j=0;j<data.length;j+=4) {
    const r=data[j], g=data[j+1], b=data[j+2];
    peak = Math.max(peak,red[r],green[g],blue[b]);
    if (r===255 || g===255 || b===255) clipped=true;
  }
  const margin = Math.max(profile.controlError ?? 0,...profile.errors);
  if (clipped || peak >= .995) return 'Possible clipping · reduce 1 EV and recheck';
  if (!(peak > Math.max(.02,margin))) return 'Signal too low for ETTR';
  const headroom = Math.log2(1/peak);
  const correction = Math.min(2,Math.floor(3*Math.log2(target/(peak+margin)))/3);
  return 'Estimated headroom ' + headroom.toFixed(2) + ' EV · ETTR ' +
    (correction>0?'+':'') + correction.toFixed(2) + ' EV · recheck';
}
