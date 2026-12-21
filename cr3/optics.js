// Use the same 16,384 intervals and crop computed by Photographer's Frame.
// Each band is remapped in place. Cache only rows reachable by a vertical
// displacement so a full second RGB16 image is never allocated.
const N = 16384;
function axis(size, center, factor) {
  return Float64Array.from({ length: size }, (_, i) => (i - center) ** 2 * factor);
}
function lookup(table, index) {
  const i = index | 0;
  return table[i] + (index - i) * (table[i+1] - table[i]);
}
export function geometry(w, h, profile, strength, forward = false, batch = 1, budget = Infinity) {
  const [a,b,c,red,blue,k1,k2,k3,crop] = profile;
  const cx = (w-1)/2, cy = (h-1)/2;
  const radius = Math.hypot(cx, cy);
  const x2 = axis(w, cx, N/(radius*radius));
  const y2 = axis(h, cy, N/(radius*radius));
  const gain = new Float64Array(N+2), scale = new Float64Array(N+2);
  let min = Infinity, max = 0, positive = true;
  for (let i = 0; i <= N; ++i) {
    const t = i/N;
    const r = crop * radius / Math.min(cx,cy) * Math.sqrt(t);
    const s = crop * (((a*r+b)*r+c)*r + (1-a-b-c));
    min = Math.min(min, s);
    max = Math.max(max, s);
    scale[i] = s;
    const light = 1+t*(k1+t*(k2+t*k3));
    positive = positive && light > 0;
    gain[i] = positive ? 1 + strength*(1/light-1) : 0;
  }
  gain[N+1] = gain[N];
  scale[N+1] = scale[N];
  const past = Math.ceil(cy*Math.max(0, max*Math.max(1,red,blue)-1))+1;
  const future = Math.ceil(cy*Math.max(0, 1-min*Math.min(1,red,blue)))+1;
  // Process four mirrored points per radius. Index the source through a
  // ring of row pairs ordered from the two edges towards the center.
  const halfH = (h+1) >>> 1, halfW = (w+1) >>> 1;
  const reach = Math.max(past, future);
  // Two output rows cost 12*w bytes. Each extra row pair in the three
  // float rings costs another 24*w. Keep them inside the compressed span
  // when possible, leaving the displacement halo and calibration tables live.
  // Below 32 pairs the extra worker barriers dominate on large displacements.
  batch = Math.min(batch, Math.max(32, Math.floor((budget - 24*w*(past+future))/(36*w))));
  const rows = forward ? Math.min(h,2*reach+1) : Math.min(halfH, past+future+batch);
  const offsets = new Int32Array(h);
  if (forward) {
    for (let y=0;y<h;y++) offsets[y]=(y%rows)*w;
  } else for (let y = 0; y < halfH; y++) {
    offsets[y] = (y%rows)*2*w;
    if (y !== h-1-y) offsets[h-1-y] = offsets[y]+w;
  }
  function fill(cache, next, data, start, bottom) {
    const a = offsets[next], b = offsets[h-1-next];
    const yy = y2[next];
    for (let x = 0; x < halfW; ++x) {
      const g = lookup(gain, x2[x]+yy), right = w-1-x;
      if (start >= 0) cache[a+x] = data[start+3*x]*g;
      if (start >= 0) cache[a+right] = data[start+3*right]*g;
      if (bottom >= 0) cache[b+x] = data[bottom+3*x]*g;
      if (bottom >= 0) cache[b+right] = data[bottom+3*right]*g;
    }
  }
  function write(cache, y, band, data, start, bottom) {
    const chroma = band === 0 ? red : band === 1 ? 1 : blue;
    const yy = y2[y], dy = y-cy;
    for (let x = 0; x < halfW; x++) {
      const s = chroma*lookup(scale, x2[x]+yy);
      const dx = (x-cx)*s, deltaY = dy*s;
      const sx = Math.max(0,cx+dx), sy = Math.max(0,cy+deltaY);
      const rx = Math.min(w-1,cx-dx), by = Math.min(h-1,cy-deltaY);
      const l = sx|0, t = sy|0;
      const r = Math.min(w-2,rx|0), b = Math.min(h-2,by|0);
      const row = offsets[t], row1 = offsets[t+1];
      const low = offsets[b], low1 = offsets[b+1];
      const right = w-1-x;
      if (start >= 0) data[start+3*x] = sample(cache,row+l,row1+l,sx-l,sy-t);
      if (start >= 0) data[start+3*right] = sample(cache,row+r,row1+r,rx-r,sy-t);
      if (bottom >= 0) data[bottom+3*x] = sample(cache,low+l,low1+l,sx-l,by-b);
      if (bottom >= 0) data[bottom+3*right] = sample(cache,low+r,low1+r,rx-r,by-b);
    }
  }
  return { offsets, x2, y2, gain, scale, fill, write, future, halfH, reach, batch, capacity: (forward?1:2)*w*rows };
}

export function correct(data, w, h, profile, strength) {
  if (w < 2 || h < 2) return;
  const {fill, write, future, halfH, capacity} = geometry(w, h, profile, strength);
  const cache = new Float32Array(capacity);
  for (let band = 0; band < 3; band++) {
    let next = 0;
    for (let y = 0; y < halfH; y++) {
      const end = Math.min(y+future+1, halfH);
      for (; next < end; next++)
        fill(cache, next, data, 3*next*w+band, 3*(h-1-next)*w+band);
      write(cache, y, band, data, 3*y*w+band, 3*(h-1-y)*w+band);
    }
  }
}

// Stream all three bands together. Demosaic each source row once, retaining
// only the vertical displacement window, including the interpolation halo.
export function correctedPairs(w, h, profile, strength, demosaic) {
  const {fill, write, future, halfH, capacity} = geometry(w, h, profile, strength);
  const cache = Array.from({length:3}, () => new Float32Array(capacity));
  const pair = new Uint16Array(6*w);
  let next = 0;
  return (y, data, top, bottom) => {
    const end = Math.min(y+future+1, halfH);
    for (; next < end; next++) {
      demosaic(next, pair, 0);
      demosaic(h-1-next, pair, 3*w);
      for (let band = 0; band < 3; band++)
        fill(cache[band], next, pair, band, 3*w+band);
    }
    for (let band = 0; band < 3; band++)
      write(cache[band], y, band, data, top+band, bottom+band);
  };
}

function sample(cache, i, k, fx, fy) {
  const upper = cache[i]+fx*(cache[i+1]-cache[i]);
  return Math.min(65535, upper + fy*(cache[k]+fx*(cache[k+1]-cache[k])-upper)+0.5);
}

let curve;
export function peakCurve() {
  // Linear-domain counterpart of CameraToneCurve.mapPeak, before sRGB encoding.
  curve ??= Float64Array.from({length: 65536}, (_, i) => {
    if (i === 0 || i === 65535) return 1;
    const x = i / 65535;
    const odds = Math.pow(x/(1-x), 1.523)*Math.exp(2);
    return 0.1 + 0.9*odds/((1+odds)*x);
  });
  return curve;
}

export function tone(data) {
  peakCurve();
  for (let i = 0; i < data.length; i+=3) {
    const g = curve[Math.max(data[i], data[i+1], data[i+2])];
    data[i] = data[i]*g+0.5;
    data[i+1] = data[i+1]*g+0.5;
    data[i+2] = data[i+2]*g+0.5;
  }
}
