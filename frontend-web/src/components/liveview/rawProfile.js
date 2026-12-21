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
