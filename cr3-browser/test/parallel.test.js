import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {decodeRaw, decodeCR3, developRaw} from '../index.js';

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

test('partition parity, error recovery, concurrent callers and transferable results', async () => {
  const file = new Blob([readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3')]);
  await assert.rejects(decodeRaw(file,{workers:3}),RangeError);
  await assert.rejects(decodeRaw(file.slice(0,128),{workers:2}));
  const [raw,rgb] = await Promise.all([decodeRaw(file,{workers:2}),decodeCR3(file,{workers:4})]);
  const digest = readFileSync('test/hashes.txt','utf8').match(/^sample\.cr3 (\w+)/m)[1];
  assert.equal(hash(raw.data),digest);
  assert.ok(rgb.data.buffer instanceof ArrayBuffer);
  assert.equal(hash(rgb.data),hash(developRaw(raw).data));
  const options = {workers:2,look:'natural',optics:false,exposure:-0.5};
  const natural = await decodeCR3(file,options);
  assert.equal(hash(natural.data),hash(developRaw(raw,options).data));
});

test('lossless planes reject bad prefixes, short tails, invalid quotients and out-of-range samples', () => {
  const memory = new WebAssembly.Memory({initial:2,maximum:16384,shared:true});
  const module = new WebAssembly.Module(readFileSync('dist/render.wasm'));
  const {lossless} = new WebAssembly.Instance(module,{env:{memory}}).exports;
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
