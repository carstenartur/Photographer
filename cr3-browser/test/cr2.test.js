import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {decodeCR2Raw,decodeCR2,decodeCR2Strips,decodeCR2Preview,extractCR2Preview} from '../index.js';

// Synthetic 4x2, two equal slices, two components, predictor 1, every delta +1.
const sample=()=>Uint8Array.from(Buffer.from(readFileSync(new URL('tiny.hex',import.meta.url),'utf8').trim(),'hex')).buffer;
test('CR2 scan is reordered before RGB16 development',async()=>{
  const file=sample();
  assert.deepEqual([...(await decodeCR2Raw(file)).data],[8193,8193,8194,8194,8194,8194,8195,8195]);
  assert.equal((await extractCR2Preview(file)).size,4);
  assert.equal((await decodeCR2Preview(file)).width,2);
  const out=new Uint16Array(24);
  await decodeCR2Strips(file,({y,data})=>out.set(data,y*12));
  assert.deepEqual(out,(await decodeCR2(file)).data);
});
test('reject inconsistent slice geometry and truncated data',async()=>{
  const file=sample();
  await assert.rejects(decodeCR2Raw(file.slice(0,830)));
  new Uint8Array(file)[402]=3;
  await assert.rejects(decodeCR2Raw(file));
});

test('CR2 preview resolves ranges and reuses them for the original',async t=>{
  const {openCR2}=await import('../index.js');
  const input=new Uint8Array(65536);
  input.set(new Uint8Array(sample()));
  t.mock.method(globalThis,'fetch',async (_,{headers})=>{
    const [a,b]=headers.Range.match(/\d+/g).map(Number);
    const end=Math.min(b,input.length-1);
    return new Response(input.slice(a,end+1),{status:206,headers:{
      'Content-Range':`bytes ${a}-${end}/${input.length}`
    }});
  });
  const reader=openCR2('https://example.org/capture.cr2');
  assert.equal((await reader.preview()).size,4);
  assert.ok(reader.bytes<input.length);
  assert.equal((await reader.metadata()).cameraModel,'Canon EOS 6D');
  assert.deepEqual(new Uint8Array(await (await reader.file()).arrayBuffer()),input);
  assert.equal(reader.bytes,input.length);
});

test('file-backed and in-memory CR2 reuse respect buffer bounds',async()=>{
  const {decodeCR2RawInto}=await import('../index.js');
  const data=new Uint16Array(8);
  for(const input of [sample(),new Blob([sample()])]) {
    data.fill(0);
    assert.equal((await decodeCR2RawInto(input,data)).data,data);
    assert.deepEqual(data,(await decodeCR2Raw(input)).data);
    await assert.rejects(decodeCR2RawInto(input,data.subarray(1)));
    assert.deepEqual(await decodeCR2Preview(input),await decodeCR2Preview(sample()));
  }
  const file=sample();
  await assert.rejects(decodeCR2RawInto(file,new Uint16Array(file,0,8)));
});
