import {geometry} from '../optics.js';
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {decodeRaw, decodeCR3, decodeCR3Into, developRaw} from '../index.js';

const hash = data => createHash('sha256').update(data).digest('hex');

test('SIMD pairs preserve odd edges, crop phase, matrix, clipping and all CFA patterns', () => {
  const memory = new WebAssembly.Memory({initial:2,maximum:16384,shared:true});
  const module = new WebAssembly.Module(readFileSync('dist/render.wasm'));
  const {render} = new WebAssembly.Instance(module,{env:{memory}}).exports;
  const data = new Uint16Array(memory.buffer,65536,72);
  for (let i=0; i<data.length; ++i) data[i] = i*8777;
  const matrix = [1.25,-.2,-.05,-.2,1.35,-.15,-.1,-.15,1.25];
  new Float64Array(memory.buffer,66000,9).set(matrix);
  for (const pattern of ['RGGB','GRBG','GBRG','BGGR']) {
    for (const activeArea of [[0,0,9,8],[1,1,7,5],[2,1,2,2]]) {
      const [x,y,w,h] = activeArea;
      const raw = {width:9,height:8,pattern,data,activeArea,matrix,black:42,white:65535,gains:[1,1,1]};
      const expected = developRaw(raw,{white:65535,black:0});
      render(65536+2*(9*y+x),18,67000,w,h,pattern.indexOf('R')^(x&1)^((y&1)<<1),0,66000,0,h);
      assert.deepEqual(new Uint16Array(memory.buffer,67000,w*h*3),expected.data);
    }
  }
});

test('SIMD quantization saturates each lane independently at both RGB16 limits', () => {
  const memory = new WebAssembly.Memory({initial:2,maximum:16384,shared:true});
  const module = new WebAssembly.Module(readFileSync('dist/render.wasm'));
  const {render} = new WebAssembly.Instance(module,{env:{memory}}).exports;
  const data = new Uint16Array(memory.buffer,65536,8);
  data.set([65535,65535,65535,65535,65535,65535,65535,65535]);
  const matrix = new Float64Array(memory.buffer,66000,9);
  for (const factor of [-1e9,-1,0,0.5,1,1e9]) {
    matrix.set([factor,0,0,0,1,0,0,0,-factor]);
    render(65536,8,67000,4,2,0,0,66000,0,2);
    const clip = n => Math.min(65535,Math.max(0,Math.round(n*65535)));
    const expected = Uint16Array.from(Array(8).fill([clip(factor),65535,clip(-factor)]).flat());
    assert.deepEqual(new Uint16Array(memory.buffer,67000,24),expected);
  }
});

test('partition parity, error recovery, concurrent callers and transferable results', async () => {
  class ChunkedInput extends Blob {
    arrayBuffer() { throw Error('Unexpected full-file allocation'); }
    slice(start, end) {
      assert.ok(end-start < this.size);
      return super.slice(start,end);
    }
  }
  const file = new ChunkedInput([readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3')]);
  await assert.rejects(decodeRaw(file,{workers:3}),RangeError);
  await assert.rejects(decodeRaw(file.slice(0,128),{workers:2}));
  class TruncatedInput extends Blob {
    slice() { return new Blob([]); }
  }
  await assert.rejects(decodeRaw(new TruncatedInput([new Uint8Array(32)]),{workers:2}),/Short CR3 read/);
  const [raw,rgb] = await Promise.all([decodeRaw(file,{workers:2}),decodeCR3(file,{workers:4})]);
  const digest = readFileSync('test/hashes.txt','utf8').match(/^sample\.cr3 (\w+)/m)[1];
  assert.equal(hash(raw.data),digest);
  assert.ok(rgb.data.buffer instanceof ArrayBuffer);
  assert.equal(hash(rgb.data),hash(developRaw(raw).data));
  const options = {workers:2,look:'natural',optics:false,exposure:-0.5};
  const natural = await decodeCR3Into(file,rgb.data,options);
  assert.equal(natural.data,rgb.data);
  assert.equal(hash(natural.data),hash(developRaw(raw,options).data));
});

test('fresh sRGB16 matches separate Bayer storage across strips and keeps previous frames intact', async () => {
  const file = readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3');
  const input = file.buffer.slice(file.byteOffset,file.byteOffset+file.byteLength);
  const original = hash(new Uint8Array(input));
  const opts = {workers:4,transfer:'srgb',crop:false,optics:false};
  const image = await decodeCR3(input,opts);
  const before = hash(image.data);
  const separate = new Uint16Array(image.data.length);
  const other = await decodeCR3Into(input,separate,{...opts,workers:2});
  assert.equal(hash(other.data),before);
  assert.equal(hash(image.data),before);
  assert.equal(hash(new Uint8Array(input)),original);
});

test('lossless planes reject bad prefixes, short tails, invalid quotients and out-of-range samples', () => {
  const memory = new WebAssembly.Memory({initial:2,maximum:16384,shared:true});
  const module = new WebAssembly.Module(readFileSync('dist/render.wasm'));
  const {lossless,initializeRice} = new WebAssembly.Instance(module,{env:{memory}}).exports;
  initializeRice();
  const bytes = new Uint8Array(memory.buffer,65536,24);
  const output = new Uint16Array(memory.buffer,65600,16);
  const read = (size,width=1,rows=1) => lossless(65536,size,65600,width,rows,16);
  assert.throws(() => read(8),WebAssembly.RuntimeError);
  bytes[5] = 0x20;
  read(8);
  assert.equal(output[0],8192);
  assert.throws(() => read(7),WebAssembly.RuntimeError);
  bytes[8] = 0x80;
  assert.throws(() => read(8,2),WebAssembly.RuntimeError);
  read(9,2);
  assert.equal(output[2],8192);
  bytes[8] = 0;
  assert.throws(() => read(16,2),WebAssembly.RuntimeError);
  // Escape at quotient 41, followed by a 21-bit residual.
  bytes[13] = 0x40;
  read(16,2);
  bytes[13] |= 0x20;
  assert.throws(() => read(16,2),WebAssembly.RuntimeError);
  // Row of four equal samples, followed by a run to the right edge.
  bytes.fill(0,8);
  bytes[8] = 0b10010111;
  bytes[9] = 0b11000000;
  read(10,4,2);
  for (let i=0;i<16;i+=2) assert.equal(output[i],8192);
  // Resume a run across a strip boundary. The first row is the predictor halo.
  output.fill(0);
  lossless(65536,10,65600,4,1,16,65632,0);
  assert.throws(() => lossless(65536,9,65616,4,1,16,65632,1),WebAssembly.RuntimeError);
  lossless(65536,10,65616,4,1,16,65632,1);
  for (let i=0; i<16; i+=2) assert.equal(output[i],8192);
});

test('Rice byte prefixes cover the Regelsuche design and the entire table', () => {
  const memory = new WebAssembly.Memory({initial:2,maximum:16384,shared:true});
  const module = new WebAssembly.Module(readFileSync('dist/render.wasm'));
  const {initializeRice,ricePrefix} = new WebAssembly.Instance(module,{env:{memory}}).exports;
  initializeRice();
  const design = [128,0,96,254,1,2,4,8,16,32,255];
  for (const prefix of new Set([...design,...Array.from({length:256},(_,i)=>i)])) {
    for (let k=0;k<16;k++) {
      const q = Math.clz32(prefix)-24, size = q+1+k;
      const symbol = (q<<k) | ((prefix>>>(8-size))&((1<<k)-1));
      assert.equal(ricePrefix(k,BigInt(prefix)<<56n),size>8?0:(symbol<<4)|size);
    }
  }
});

test('lens lookahead consumes each live strip before reuse across the odd centre', async () => {
  await checkLens(29,37,3,[0,0,0,1.001,0.999,-0.1,0,0,0.72],true);
});

test('SIMD lens coordinates agree with scalar taps at edges, integers and both sides of centre', async () => {
  for (const [w,h] of [[2,2],[8,11],[11,8],[30,38]]) {
    for (const crop of [1,1.05,0.9999999999999999]) {
      await checkLens(w,h,3,[0,0,0,1,1,0,0,0,crop],false);
    }
  }
});

async function checkLens(w,h,span,profile,lookahead) {
  for (const file of ['dist/render.wasm','dist/render-relaxed.wasm']) {
    const bytes = readFileSync(file);
    if (file.endsWith('-relaxed.wasm') && !WebAssembly.validate(bytes)) continue;
    await checkLensKernel(w,h,span,profile,lookahead,new WebAssembly.Module(bytes));
  }
}

async function checkLensKernel(w,h,span,profile,lookahead,module) {
  const {correct:reference} = await import('../optics.js');
  const memory = new WebAssembly.Memory({initial:16,maximum:16384,shared:true});
  const {correct,cacheRow} = new WebAssembly.Instance(module,{env:{memory}}).exports;
  const half=Math.ceil(h/2);
  const optics=geometry(w,h,profile,1,false,span);
  if (lookahead) assert.ok(optics.future > span);
  const src=Uint16Array.from({length:3*w*h},(_,i)=>(i*1397)&65535);
  const expected=src.slice();
  reference(expected,w,h,profile,1);
  const result=new Uint16Array(src.length);
  let cursor=65536;
  const maps=[optics.offsets,optics.x2,optics.y2,optics.gain,optics.scale].map(v=>{
    const ptr=cursor;
    new v.constructor(memory.buffer,ptr,v.length).set(v);
    cursor+=Math.ceil(v.byteLength/8)*8;
    return ptr;
  });
  const ptr=cursor+12*optics.capacity;
  const pair=new Uint16Array(memory.buffer,ptr,6*w*span);
  for (let first=-optics.future, end;first<half;first=end) {
    end=Math.min(first<0?0:half,first+span);
    pair.fill(0xa55a);
    for(let i=0;i<end-first;i++) {
      const row=first+i+optics.future;
      if(row>=half) break;
      pair.set(src.subarray(3*w*row,3*w*(row+1)),3*w*i);
      pair.set(src.subarray(3*w*(h-row-1),3*w*(h-row)),pair.length-3*w*(i+1));
      for(const [which,at] of [[row,i],[h-row-1,2*span-i-1]])
        cacheRow(ptr+6*w*at,w,h,which,...maps.slice(0,4),cursor,cursor+4*optics.capacity,cursor+8*optics.capacity);
    }
    if(first<0) continue;
    correct(ptr,w,h,profile[3],profile[4],cursor,cursor+4*optics.capacity,cursor+8*optics.capacity,
      maps[0],maps[1],maps[2],maps[4],first,first,end,span,0,false);
    const lower=Math.min(end-first,h-half-first);
    result.set(pair.subarray(0,3*w*(end-first)),3*w*first);
    result.set(pair.subarray(pair.length-3*w*lower),3*w*(h-first-lower));
  }
  assert.deepEqual(result,expected);
}

test('caller-owned RGB16 rejects aliases and preserves adjacent elements',async()=>{
  const file=readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3');
  await assert.rejects(decodeCR3Into(file.buffer,new Uint16Array(file.buffer,0,1)),/alias/);
  const input=new Blob([file]);
  await assert.rejects(decodeCR3Into(input,new Uint16Array(3)),RangeError);
  const {activeArea:[,,width,height]}=await (await import('../index.js')).readMetadata(input);
  const storage=new Uint16Array(width*height*3+2);
  storage[0]=storage[storage.length-1]=37;
  const destination=storage.subarray(1,-1);
  const result=await decodeCR3Into(input,destination);
  assert.equal(result.data,destination);
  assert.equal(storage[0],37);
  assert.equal(storage.at(-1),37);
  assert.equal(hash(result.data),'457d0e7461c62bb612bc98e314ea0911406692594661ed0eb53e184dbc2b97e0');
});

test('lens strip budget respects the requested size and avoids excessive barriers',()=>{
  const profile=[0,0,0,1.001,0.999,-0.1,0,0,0.72];
  const plan=(span,bytes)=>geometry(100,400,profile,1,false,span,bytes).batch;
  assert.equal(plan(128,0),32);
  assert.equal(plan(128,1e6),128);
  assert.equal(plan(3,0),3);
});
