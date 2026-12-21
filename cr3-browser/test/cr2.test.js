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

test('borrowed CR2 segments cover each pixel once, including one-column slices',async()=>{
  const {decodeCR2Segments,developRaw}=await import('../index.js');
  const {cr2Options}=await import('../cr2.js');
  for(const [count,span,last] of [[0,4,4],[1,1,3],[1,3,1],[3,1,1],[1,2,2]]) {
    const file=sample();
    new Uint8Array(file,400,6).set([count,0,span,0,last,0]);
    const raw=await decodeCR2Raw(file);
    const expected=developRaw(raw,cr2Options());
    const pixels=new Uint16Array(24),seen=new Uint8Array(8);
    const info=await decodeCR2Segments(file,({x,y,width,data})=>{
      assert.equal(data.length,3*width);
      for(let i=0;i<width;i++) seen[y*4+x+i]++;
      pixels.set(data,(y*4+x)*3);
    });
    assert.ok(!('data' in info));
    assert.deepEqual(seen,new Uint8Array(8).fill(1));
    assert.deepEqual(pixels,expected.data);
  }
  await assert.rejects(decodeCR2Segments(sample(),async()=>{}),/synchronous/);
});

test('SOF3 WASM and JS agree including the last bits, invalid codes and missing EOI',async()=>{
  const {lossless}=await import('../lossless.js');
  for(const wasm of [true,false]){
    const data=new Uint16Array(8);
    const decode=async bytes=>lossless(bytes,4,2,null,{count:1,span:2,last:2,data,wasm});
    const bytes=new Uint8Array(sample(),800,56);
    await decode(bytes);
    assert.deepEqual(data,(await decodeCR2Raw(sample())).data);
    await assert.rejects(decode(bytes.subarray(0,55)));
    bytes[52]=0xfe;
    await assert.rejects(decode(bytes));
  }
});

test('rolling rows match full development across cropped uneven slices and CFA phases',async()=>{
  const {canonRows,developRaw}=await import('../develop.js');
  const data=Uint16Array.from({length:14*11},(_,i)=>(i*713)%16384);
  for(const pattern of ['RGGB','GBRG']) for(const crop of [false,true]) {
    const meta={...await (await import('../index.js')).readCR2Metadata(sample()),
      pattern,width:14,height:11,activeArea:[2,2,9,7]};
    const options={look:'linear',crop};
    const {collect,result}=canonRows(meta,options);
    for(const [start,n] of [[0,5],[5,5],[10,4]])
      for(let y=0;y<11;y++) collect(data.subarray(14*y,14*y+14),y,start,n);
    assert.deepEqual(result,developRaw({...meta,data},options));
  }
});
