import {test} from 'node:test';
import assert from 'node:assert/strict';
import {decodeDNGRaw,decodeDNG,decodeDNGPreview,decodeDNGStrips,
  readDNGMetadata,openDNG,extractDNGPreview} from '../index.js';

import {sample, linear, lossless} from './dng-fixtures.mjs';
test('DNG sub-IFDs, byte order, packed rows and RGB16 strips',async()=>{
  for(const bits of [10,12,14,16]) for(const le of [true,false]) {
    const b=sample(bits,le);
    assert.equal((await readDNGMetadata(b)).bitDepth,bits);
    assert.deepEqual([...(await decodeDNGRaw(b)).data],[1,2,3,4]);
  }
  const file=new Blob([sample()]);
  assert.equal((await extractDNGPreview(file)).size,4);
  const rgb=await decodeDNG(file);
  assert.equal((await decodeDNGPreview(file)).width,1);
  const out=new Uint16Array(rgb.data.length);
  await decodeDNGStrips(file,({y,data})=>out.set(data,y*6));
  assert.deepEqual(rgb.data,out);
  await assert.rejects(decodeDNGRaw(sample().slice(0,40001)));
  await assert.rejects(decodeDNGRaw(sample(16,true,8)));
});
test('sparse HTTP preview avoids the mosaic and file fills gaps only',async t=>{
  const file=sample();
  t.mock.method(globalThis,'fetch',async(url,{headers})=>{
    const [p,end]=headers.Range.match(/\d+/g).map(Number);
    const last=Math.min(file.byteLength-1,end);
    return new Response(file.slice(p,last+1),{status:206,headers:{
      'Content-Range':'bytes '+p+'-'+last+'/'+file.byteLength}});
  });
  const reader=openDNG('https://example.test/test.dng');
  assert.equal((await reader.metadata()).width,2);
  assert.equal((await reader.preview()).size,4);
  assert.ok(reader.bytes<40000);
  assert.deepEqual(await (await reader.file()).arrayBuffer(),file);
  assert.equal(reader.bytes,file.byteLength);
});
test('SOF3 lossless predictor modes and invalid entropy',async()=>{
  for(let mode=1;mode<=7;mode++) {
    // One 12-bit component. Single one-bit code for category 0.
    const jpeg=lossless(mode);
    const raw=await decodeDNGRaw(sample(12,true,7,jpeg));
    assert.deepEqual([...raw.data],[2048,2048,2048,2048]);
    await assert.rejects(decodeDNGRaw(sample(12,true,7,jpeg.slice(0,-2))));
  }
});
test('LinearRaw skips CFA interpolation and applies linearization table',async()=>{
  const b=linear(), data=new Uint8Array(b);
  const raw=await decodeDNGRaw(b);
  assert.equal(raw.pattern,'RGB');
  assert.equal(raw.data[11],220);
  assert.deepEqual((await decodeDNG(b,{look:'linear'})).data,raw.data);
  assert.equal((await decodeDNGPreview(b,{maxEdge:1})).width,1);
  data[40000]=33;
  await assert.rejects(decodeDNGRaw(b),/linearization/);
});
