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
