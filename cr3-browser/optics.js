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
export function correct(data, w, h, profile, strength) {
  if (w < 2 || h < 2) return;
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
  const distance = Math.ceil(cy*Math.max(1-min*Math.min(1,red,blue), max*Math.max(1,red,blue)-1))+2;
  const rows = Math.min(h, 2*distance+1);
  const cache = new Float32Array(w*rows);
  for (let band = 0; band < 3; band++) {
    const chroma = band === 0 ? red : band === 1 ? 1 : blue;
    let next = 0;
    for (let y = 0; y < h; y++) {
      const end = Math.min(y+distance+1, h);
      for (; next < end; next++) {
        const offset = (next%rows)*w;
        const yy = y2[next];
        for (let x = 0, j = 3*next*w+band; x < w; x++, j+=3)
          cache[offset+x] = data[j]*lookup(gain, x2[x]+yy);
      }
      const yy = y2[y];
      for (let x = 0, j = 3*y*w+band; x < w; x++, j+=3) {
        const s = chroma*lookup(scale, x2[x]+yy);
        const sx = Math.max(0, Math.min(w-1, cx+(x-cx)*s));
        const sy = Math.max(0, Math.min(h-1, cy+(y-cy)*s));
        const l = Math.min(w-2,sx|0), t = Math.min(h-2,sy|0);
        const fx = sx-l, fy = sy-t;
        const i = (t%rows)*w+l, k = ((t+1)%rows)*w+l;
        const upper = cache[i]+fx*(cache[i+1]-cache[i]);
        data[j] = Math.min(65535, upper + fy*(cache[k]+fx*(cache[k+1]-cache[k])-upper)+0.5);
      }
    }
  }
}

let curve;
export function tone(data) {
  // Linear-domain counterpart of CameraToneCurve.mapPeak, before sRGB encoding.
  curve ??= Float64Array.from({length: 65536}, (_, i) => {
    if (i === 0 || i === 65535) return 1;
    const x = i / 65535;
    const odds = Math.pow(x/(1-x), 1.523)*Math.exp(2);
    return 0.1 + 0.9*odds/((1+odds)*x);
  });
  for (let i = 0; i < data.length; i+=3) {
    const g = curve[Math.max(data[i], data[i+1], data[i+2])];
    data[i] = data[i]*g+0.5;
    data[i+1] = data[i+1]*g+0.5;
    data[i+2] = data[i+2]*g+0.5;
  }
}
