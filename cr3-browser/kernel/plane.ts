// CRX V1, lossless 14-bit Bayer. The Java decoder validates the track and
// directory before dispatch. State is private to the worker's Wasm instance.
let base: i32, pos: i32, limit: i32, k: i32, runIndex: i32;

// The coordinator fills the immutable table once in the reserved page.
const PREFIX: i32 = 32768;
const WIDTHS: i32 = PREFIX+4096;
export function initializeRice(): void {
  for (let k=0; k<=15; k++) {
    for (let units=0; units<=12; units++) {
      let next = max(0,min(15,k-<i32>(units==0)+<i32>(units>=6)+<i32>(units>=12)));
      store<u8>(WIDTHS+16*k+units,<u8>next);
    }
  }
  for (let width=0; width<8; ++width) {
    for (let byte=1; byte<256; ++byte) {
      let zeros = clz(byte)-24, size = zeros+1+width;
      if (size > 8) continue;
      let symbol = (zeros-1 << width) + (byte >>> (8-size));
      store<u16>(PREFIX+2*((width<<8)+byte), <u16>((symbol<<4)|size));
    }
  }
}

@inline
export function ricePrefix(width: i32, word: u64): i32 {
  return width < 8 ? <i32>load<u16>(PREFIX+2*((width<<8)+<i32>(word>>>56))) : 0;
}

@inline
function peek(): u64 {
  let index = pos >>> 3;
  let word: u64 = 0;
  if (index+8 <= limit) {
    word = bswap(load<u64>(base+index));
  } else {
    for (let i=index; i<limit; ++i)
      word |= <u64>load<u8>(base+i) << (56-8*(i-index));
  }
  return word << (pos&7);
}

@inline
function take(n: i32): i32 {
  if (n == 0) return 0;
  let value = <i32>(peek() >>> (64-n));
  pos += n;
  if (pos > limit*8) unreachable();
  return value;
}

@inline
function residual(): i32 {
  let word = peek();
  let entry = ricePrefix(k,word);
  if (entry != 0 && pos+8 <= limit*8) {
    pos += entry&15;
    return entry>>>4;
  }
  let zeros = <i32>clz(word);
  if (zeros >= 41) {
    if (zeros != 41) unreachable();
    pos += 42;
    return take(21);
  }
  let size = zeros+1+k;
  pos += size;
  if (pos > limit*8) unreachable();
  return ((zeros-1)<<k) + <i32>(word >>> (64-size));
}

@inline
function reconstruct(prediction: i32, symbol: i32): i32 {
  let value = prediction + ((symbol>>1) ^ -(symbol&1));
  if (<u32>value >= 16384) unreachable();
  return value;
}

@inline
function adapt(stat: i32): void {
  let units = stat >>> k;
  k = max(0,min(15,k-<i32>(units==0)+<i32>(units>=6)+<i32>(units>=12)));
}

function copies(remaining: i32): i32 {
  let count = 1;
  while (count < remaining) {
    let n = runIndex < 16 ? runIndex>>2 : runIndex < 24 ? (runIndex>>1)-4 : runIndex-16;
    if (!take(1)) {
      count += take(n);
      runIndex = max(0,runIndex-1);
      break;
    }
    count += 1<<n;
    if (count <= remaining) runIndex = min(31,runIndex+1);
  }
  return min(remaining,count);
}

// A zero state pointer selects a single pass. For resumed chunks the
// preceding row of this plane is available one stride before out.
export function lossless(start: i32, bytes: i32, out: i32, width: i32, rows: i32, stride: i32,
    state: i32, resume: bool): void {
  base = start;
  limit = bytes;
  let left: i32;
  if (resume) {
    pos = load<i32>(state);
    k = load<i32>(state+4);
    runIndex = load<i32>(state+8);
    out -= stride;
  } else {
    pos = 0;
    k = 2;
    runIndex = 0;
    if (bytes < 8 || take(32) != 0 || take(18) != 128) unreachable();
    left = reconstruct(8192,take(14));
    store<u16>(out,left);
    for (let x=1; x<width; ++x) {
      let symbol = residual();
      left = reconstruct(left,symbol);
      store<u16>(out+x*4,left);
      adapt(symbol*2);
    }
  }
  for (let y=resume ? 0 : 1; y<rows; ++y) {
    let previous = out;
    out += stride;
    let above: i32 = load<u16>(previous);
    left = above;
    let diagonal = above;
    let x = 0;
    // Keep the common Rice path in registers. Refill from the exact bit
    // position on a run, an escape or an incomplete final word.
    let word: u64 = 0, available = 0, bit = pos, widthK = k;
    while (x < width-1) {
      let right: i32 = load<u16>(previous+4*x+4);
      let prediction: i32;
      if (((left^above)|(above^right)) == 0) {
        pos = bit;
        available = 0;
        if (take(1)) {
          let end = x+copies(width-x);
          while (x<end) store<u16>(out+4*x++,left);
          bit = pos;
          if (x==width) break;
          above = load<u16>(previous+4*x);
          if (x==width-1) {
            diagonal = left;
            break;
          }
          right = load<u16>(previous+4*x+4);
        }
        bit = pos;
        prediction = above;
      } else {
        prediction = left+above-min(max(left,above),max(min(left,above),diagonal));
      }
      if (available < 16 && (bit>>>3)+8 <= bytes) {
        word = bswap(load<u64>(start+(bit>>>3))) << (bit&7);
        available = 64-(bit&7);
      }
      let zeros = <i32>clz(word);
      let size = zeros+1+widthK;
      let symbol: i32;
      if (size <= available && zeros < 41) {
        symbol = ((zeros-1)<<widthK) + <i32>(word >>> (64-size));
        word <<= size;
        bit += size;
        available -= size;
      } else {
        pos = bit;
        k = widthK;
        symbol = residual();
        bit = pos;
        available = 0;
      }
      left = reconstruct(prediction,symbol);
      store<u16>(out+4*x++,left);
      let units = ((symbol&~1)+2*abs(right-above)) >>> widthK;
      widthK = load<u8>(WIDTHS+16*widthK+min(units,12));
      diagonal = above;
      above = right;
    }
    pos = bit;
    k = widthK;
    if (x<width) {
      let prediction = left+above-min(max(left,above),max(min(left,above),diagonal));
      let symbol = residual();
      store<u16>(out+4*x,reconstruct(prediction,symbol));
      adapt(symbol*2);
    }
  }
  if (state) {
    store<i32>(state,pos);
    store<i32>(state+4,k);
    store<i32>(state+8,runIndex);
  }
}
