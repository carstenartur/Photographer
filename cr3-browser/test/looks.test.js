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
