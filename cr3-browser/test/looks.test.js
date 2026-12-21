import {test} from 'node:test';
import assert from 'node:assert/strict';
import {developRaw, developStrips} from '../develop.js';

const raw = {width:4,height:4,pattern:'RGGB',cameraModel:'Canon EOS R5',
  toneSupported:true, gains:[1,1,1], matrix:[1,0,0,0,1,0,0,0,1],
  black:0,white:65535,data:new Uint16Array(16).fill(8192)};
test('camera, natural and linear agree in strip and full paths',async()=>{
  const peaks = new Set();
  for (const look of ['camera','natural','linear']) {
    const rgb = developRaw(raw,{look});
    peaks.add(rgb.data[0]);
    assert.ok(rgb.data.every(v=>v===rgb.data[0]));
    assert.equal(rgb.toned,look!=='linear');
    await developStrips(raw,({pair})=>assert.deepEqual(pair.subarray(0,48),rgb.data),{look});
  }
  assert.equal(peaks.size,3);
  assert.equal(developRaw(raw,{cameraTone:false}).data[0],8192);
  assert.throws(()=>developRaw(raw,{look:'invalid'}), RangeError);
});

test('preview respects already encoded sRGB16 input', async () => {
  const {renderPreview} = await import('../develop.js');
  const previous = globalThis.ImageData;
  try {
    globalThis.ImageData = class {
      constructor(w,h) { this.data = new Uint8ClampedArray(w*h*4); }
    };
    const image = {width:1,height:1,data:new Uint16Array([0,32768,65535])};
    assert.deepEqual([...renderPreview(image).data],[0,188,255,255]);
    assert.deepEqual([...renderPreview({...image,transfer:'srgb'}).data],[0,128,255,255]);
  } finally {
    if (previous === undefined) delete globalThis.ImageData;
    else globalThis.ImageData = previous;
  }
});
