export {lossless, initializeRice, ricePrefix} from "./plane";
// Memory is allocated by the coordinator. All addresses are byte offsets.
// No managed allocations or writes to the module's static storage.
@inline
function pair(a: f64, b: f64): v128 {
  return f64x2.replace_lane(f64x2.splat(a), 1, b);
}

@inline
function avg(a: v128, b: v128): v128 {
  return f64x2.mul(f64x2.add(a, b), f64x2.splat(0.5));
}

@inline
function pixels(p: i32): v128 {
  return f64x2.convert_low_i32x4_s(i32x4.extend_low_i16x8_u(v128.load32_zero(p)));
}

@inline
function horizontal(p: i32, left: i32, right: i32): v128 {
  if (left == -2 && right == 4) {
    let v = i32x4.extend_low_i16x8_u(v128.load64_zero(p-2));
    let sum = i32x4.add(v,i32x4.shuffle(v,v,2,3,0,1));
    return f64x2.mul(f64x2.convert_low_i32x4_s(sum),f64x2.splat(0.5));
  }
  return pair((<f64>load<u16>(p+left)+load<u16>(p+2))*0.5,
              (<f64>load<u16>(p)+load<u16>(p+right))*0.5);
}

@inline
function subtract(value: v128, black: f64): v128 {
  return f64x2.pmax(f64x2.splat(0), f64x2.sub(value, f64x2.splat(black)));
}

// The inputs are unsigned 16-bit samples or sums of two of them. They
// fit in signed 32-bit lanes. For the output, saturation to signed i32
// followed by unsigned narrowing clamps each rounded code to 0..65535.
@inline
function storePair(first: i32, second: i32, v: v128): void {
  let codes = i32x4.trunc_sat_f64x2_s_zero(f64x2.add(v, f64x2.splat(0.5)));
  let packed = i16x8.narrow_i32x4_u(codes,codes);
  v128.store16_lane(first,packed,0);
  v128.store16_lane(second,packed,1);
}

@inline
function channel(p: i32, m: i32, r: v128, g: v128, b: v128): void {
  let v = f64x2.add(f64x2.add(f64x2.mul(r, f64x2.splat(load<f64>(m))),
    f64x2.mul(g, f64x2.splat(load<f64>(m+8)))), f64x2.mul(b, f64x2.splat(load<f64>(m+16))));
  storePair(p,p+6,v);
}

// Red site is relative to the cropped origin. Reflect at the active edges.
export function render(src: i32, stride: i32, dst: i32, w: i32, h: i32,
    red: i32, black: f64, matrix: i32, start: i32, end: i32, lut: i32, peak: bool, transfer: i32,
    rows: i32, x2: i32, y2: i32, gain: i32, redCache: i32, greenCache: i32, blueCache: i32): void {
  for (let y=start; y<end; ++y) {
    let up = y == 0 ? stride : -stride, down = y == h-1 ? -stride : stride;
    let redRow = (y&1) == red>>1;
    for (let x=0; x<w; x+=2) {
      // For an odd width the final pair overlaps by one pixel.
      let col = min(x, w-2);
      let p = src + y*stride + col*2;
      let l = col == 0 ? 2 : -2, r = col == w-2 ? 0 : 4;
      let center = pixels(p), a = horizontal(p,l,r);
      let b = avg(pixels(p+up), pixels(p+down));
      let cross = avg(a,b), diag = avg(horizontal(p+up,l,r), horizontal(p+down,l,r));
      let greenFirst = ((col ^ red)&1) == <i32>redRow;
      let near = greenFirst ? i64x2.shuffle(a,center,0,3) : i64x2.shuffle(center,a,0,3);
      let far = greenFirst ? i64x2.shuffle(b,diag,0,3) : i64x2.shuffle(diag,b,0,3);
      let green = greenFirst ? i64x2.shuffle(center,cross,0,3) : i64x2.shuffle(cross,center,0,3);
      let rv = subtract(redRow ? near : far,black), gv = subtract(green,black);
      let bv = subtract(redRow ? far : near,black);
      let out = dst + (y*w+col)*6;
      channel(out,matrix,rv,gv,bv);
      channel(out+2,matrix+24,rv,gv,bv);
      channel(out+4,matrix+48,rv,gv,bv);
    }
    // Finalize once per row so the overlapping last pair of an odd width
    // receives the curve exactly once.
    if (rows != 0) cacheRow(dst+y*6*w, w, h, y, rows, x2, y2, gain, redCache, greenCache, blueCache);
    if (lut != 0 || transfer != 0) finish(dst+y*6*w,dst+(y+1)*6*w,lut,peak,transfer);
  }
}

// Apply the transfer after the existing RGB16 rounding, including peak tone.
function finish(p: i32, end: i32, lut: i32, peak: bool, transfer: i32): void {
  if (transfer == 0) {
    tone(p,end,lut,peak);
    return;
  }
  if (lut == 0) {
    tone(p,end,transfer,false);
    return;
  }
  if (!peak) {
    for (; p<end; p+=2) store<u16>(p,load<u16>(transfer+2*<i32>load<u16>(lut+2*<i32>load<u16>(p))));
    return;
  }
  for (; p<end; p+=6) {
    let a = load<u16>(p), b = load<u16>(p+2), c = load<u16>(p+4);
    let g = load<f64>(lut+8*<i32>max(a,max(b,c)));
    store<u16>(p,load<u16>(transfer+2*<i32><u16>(a*g+0.5)));
    store<u16>(p+2,load<u16>(transfer+2*<i32><u16>(b*g+0.5)));
    store<u16>(p+4,load<u16>(transfer+2*<i32><u16>(c*g+0.5)));
  }
}

export function tone(p: i32, end: i32, lut: i32, peak: bool): void {
  if (!peak) {
    for (; p<end; p+=2) store<u16>(p,load<u16>(lut+2*<i32>load<u16>(p)));
    return;
  }
  for (; p<end; p+=6) {
    let a = load<u16>(p), b = load<u16>(p+2), c = load<u16>(p+4);
    let g = load<f64>(lut+8*<i32>max(a,max(b,c)));
    store<u16>(p,<u16>(a*g+0.5));
    store<u16>(p+2,<u16>(b*g+0.5));
    store<u16>(p+4,<u16>(c*g+0.5));
  }
}

@inline
function lookup(table: i32, index: f64): f64 {
  let i = <i32>index, p = table+i*8;
  return load<f64>(p)+(index-i)*(load<f64>(p+8)-load<f64>(p));
}

@inline
function line(a: i32, b: i32, fx: v128): v128 {
  let ab = f64x2.promote_low_f32x4(v128.load64_zero(a));
  let cd = f64x2.promote_low_f32x4(v128.load64_zero(b));
  let left = i64x2.shuffle(ab,cd,0,2);
  let right = i64x2.shuffle(ab,cd,1,3);
  return f64x2.add(left,f64x2.mul(fx,f64x2.sub(right,left)));
}

@inline
function samplePair(cache: i32, rows: i32, l: i32, r: i32, y: i32, fx: v128, fy: f64,
                    dst: i32, x: i32, j: i32): void {
  let a = cache+4*load<i32>(rows+y*4), b = cache+4*load<i32>(rows+y*4+4);
  let upper = line(a+4*l,a+4*r,fx), lower = line(b+4*l,b+4*r,fx);
  let value = f64x2.add(upper,f64x2.mul(f64x2.splat(fy),f64x2.sub(lower,upper)));
  storePair(dst+6*x,dst+6*j,value);
}

// A worker owns whole rows. Fill three planar rings before the barrier so
// bilinear sampling in the next phase can cross worker boundaries safely.
export function cacheRow(data: i32, w: i32, h: i32, y: i32, rows: i32,
    x2: i32, y2: i32, gain: i32, red: i32, green: i32, blue: i32): void {
  let offset = 4*load<i32>(rows+y*4);
  let dy = load<f64>(y2+min(y,h-1-y)*8);
  for (let x=0; x<(w+1)>>1; ++x) {
    let factor = lookup(gain,load<f64>(x2+x*8)+dy);
    let j = w-1-x;
    cachePixel(data+6*x,offset+4*x,factor,red,green,blue);
    cachePixel(data+6*j,offset+4*j,factor,red,green,blue);
  }
}

@inline
function cachePixel(p: i32, offset: i32, factor: f64, red: i32, green: i32, blue: i32): void {
  store<f32>(red+offset,<f32>(load<u16>(p)*factor));
  store<f32>(green+offset,<f32>(load<u16>(p+2)*factor));
  store<f32>(blue+offset,<f32>(load<u16>(p+4)*factor));
}

// Only lens coordinates use relaxed truncation. For the calibrated profiles
// they are finite, nonnegative and bounded by the image dimensions, so both
// instructions return identical integer taps. RGB values still need saturation.
@inline
function tap(v: v128): v128 {
  return ASC_FEATURE_RELAXED_SIMD ? i32x4.relaxed_trunc_f64x2_s_zero(v)
                                  : i32x4.trunc_sat_f64x2_s_zero(v);
}

@inline
function remap(cache: i32, rows: i32, w: i32, h: i32, x: i32, y: i32,
    cx: f64, cy: f64, s: f64, top: i32, bottom: i32): void {
  let dx = (x-cx)*s, dy = (y-cy)*s;
  // Coordinates are symmetric, but independent rounding matters at integer taps.
  let center = pair(cx, cy), delta = pair(dx, dy);
  let near = f64x2.pmax(f64x2.splat(0),f64x2.add(center,delta));
  let far = f64x2.pmin(pair(w-1,h-1),f64x2.sub(center,delta));
  let n = tap(near);
  let f = i32x4.min_s(tap(far),
    i32x4.replace_lane(i32x4.splat(w-2),1,h-2));
  let l = i32x4.extract_lane(n,0), t = i32x4.extract_lane(n,1);
  let r = i32x4.extract_lane(f,0), b = i32x4.extract_lane(f,1);
  let nf = f64x2.sub(near,f64x2.convert_low_i32x4_s(n));
  let ff = f64x2.sub(far,f64x2.convert_low_i32x4_s(f));
  let j = w-1-x;
  let fx = i64x2.shuffle(nf,ff,0,2);
  samplePair(cache,rows,l,r,t,fx,f64x2.extract_lane(nf,1),top,x,j);
  samplePair(cache,rows,l,r,b,fx,f64x2.extract_lane(ff,1),bottom,x,j);
}

export function correct(data: i32, w: i32, h: i32, redScale: f64, blueScale: f64,
    red: i32, green: i32, blue: i32, rows: i32, x2: i32, y2: i32, scale: i32,
    first: i32, start: i32, end: i32, span: i32, lut: i32, peak: bool, transfer: i32): void {
  let cx = (w-1)*0.5, cy = (h-1)*0.5;
  for (let y=start; y<end; ++y) {
    let top = data+6*w*(y-first), bottom = data+6*w*(2*span-1-(y-first));
    let dy = load<f64>(y2+y*8);
    for (let x=0; x<(w+1)>>1; ++x) {
      let s = lookup(scale,load<f64>(x2+x*8)+dy);
      remap(red,rows,w,h,x,y,cx,cy,redScale*s,top,bottom);
      remap(green,rows,w,h,x,y,cx,cy,s,top+2,bottom+2);
      remap(blue,rows,w,h,x,y,cx,cy,blueScale*s,top+4,bottom+4);
    }
    if (lut != 0 || transfer != 0) {
      finish(top,top+6*w,lut,peak,transfer);
      finish(bottom,bottom+6*w,lut,peak,transfer);
    }
  }
}
