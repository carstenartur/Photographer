import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {decodeCR3File} from '../node.js';
import {planBands} from '../parallel.js';
import {geometry} from '../optics.js';

const sample = new URL('../../canon-cr3-imageio/src/test/resources/samples/sample.cr3',import.meta.url);

test('file imports recover from errors and overwrite only the requested view', async () => {
  await assert.rejects(decodeCR3File(sample,{workers:1}),RangeError);
  await assert.rejects(decodeCR3File(sample,{destination:new Uint8Array(4)}),TypeError);
  await assert.rejects(decodeCR3File(new URL('./',sample)),/Invalid RAW size|EISDIR/);
  await assert.rejects(decodeCR3File(sample,{destination:new Uint16Array(3)}),RangeError);
  const image = await decodeCR3File(sample,{workers:2});
  const storage = new Uint16Array(image.data.length+2);
  storage[0] = storage[storage.length-1] = 37;
  const destination = storage.subarray(1,-1);
  const result = await decodeCR3File(sample,{destination});
  assert.equal(result.data,destination);
  assert.equal(storage[0],37);
  assert.equal(storage.at(-1),37);
  for (const data of [image.data,destination]) {
    assert.equal(createHash('sha256').update(data).digest('hex'),
      '457d0e7461c62bb612bc98e314ea0911406692594661ed0eb53e184dbc2b97e0');
  }
});

test('mirrored rings retain both taps across partial bands and the centre', () => {
  for (const h of [300,301]) for (const crop of [0.72,1.05]) {
    const w = 119, cy = (h-1)/2;
    const profile = [0.02,-0.05,0.01,1.001,0.999,0,0,0,crop];
    const optics = geometry(w,h,profile,1);
    const bands = planBands(w,h,profile,optics,17);
    const {offsets,x2,y2,scale,capacity} = optics;
    const live = new Int32Array(capacity/w).fill(-1);
    for (const {first,end,next,limit} of bands) {
      for (let y=next; y<limit; y++) {
        live[offsets[y]/w] = y;
        live[offsets[h-1-y]/w] = h-1-y;
      }
      for (let y=first; y<end; y++) for (const x of x2) {
        const r = x+y2[y], i = Math.floor(r);
        const s = scale[i]+(r-i)*(scale[i+1]-scale[i]);
        for (const factor of [profile[3],1,profile[4]]) for (const sign of [-1,1]) {
          const t = Math.max(0,Math.min(h-2,Math.floor(cy+sign*(y-cy)*(s*factor))));
          assert.equal(live[offsets[t]/w],t);
          assert.equal(live[offsets[t+1]/w],t+1);
        }
      }
    }
  }
});

test('sRGB16 applies the transfer once, after optical correction and peak tone', async () => {
  await assert.rejects(decodeCR3File(sample,{transfer:'unknown'}), RangeError);
  const image = await decodeCR3File(sample);
  const expected = Uint16Array.from({length:65536}, (_,i) => {
    const v=i/65535;
    return Math.round(65535*(v<=.0031308 ? 12.92*v : 1.055*Math.pow(v,1/2.4)-.055));
  });
  const result = await decodeCR3File(sample,{transfer:'srgb'});
  assert.equal(result.transfer,'srgb');
  assert.equal(result.data.length,image.data.length);
  for (let i=0;i<image.data.length;i++)
    if (result.data[i]!==expected[image.data[i]]) assert.fail('Transfer mismatch at '+i);
});
