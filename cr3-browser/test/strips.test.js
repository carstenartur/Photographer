import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {decodeSequence, decodeStrips, developRaw} from '../index.js';
import {developStrips} from '../develop.js';

// Reassemble only in tests to compare every output byte with alpha.4.
for (const [file, hash] of [
  ['sample', '457d0e7461c62bb612bc98e314ea0911406692594661ed0eb53e184dbc2b97e0'],
  ['eosr-iso-low', 'f151277d8254d4cb3dc7fb023e12fa28e3f6b504f7a3f7e909cc49e43681f43f']
]) {
  test('full RGB16 strip parity ' + file, async () => {
    const input = readFileSync('../canon-cr3-imageio/src/test/resources/samples/'+file+'.cr3');
    let all, rows = 0, pending = false;
    const info = await decodeStrips(new Blob([input]), async ({width, height, imageHeight, data, y}) => {
      assert.equal(pending, false);
      pending = true;
      await new Promise(resolve => setImmediate(resolve));
      all ??= new Uint16Array(3*width*imageHeight);
      assert.ok(height <= 64 && data.length === 3*width*height);
      all.set(data, y*3*width);
      rows += height;
      pending = false;
    });
    assert.equal(info.height, rows);
    assert.ok(info.corrected && info.toned && !('data' in info));
    assert.equal(createHash('sha256').update(all).digest('hex'), hash);
  });
}

test('strip boundaries, odd center row, crop, optics and tone', async () => {
  for (const height of [2,3,127,128,129,130,259]) {
    const raw = {width:23, height:height+2, activeArea:[1,1,21,height],
      data:Uint16Array.from({length:23*(height+2)},(_,i)=>i*301%16384),
      gains:[1,1,1], matrix:[1,0,0,0,1,0,0,0,1], white:16383, black:100, pattern:'GBRG',
      toneSupported:true, profile:[0,0,0,1.001,0.999,-0.2,0,0,0.91]};
    for (const options of [{}, {crop:false}, {optics:false, cameraTone:false}]) {
      const expected = developRaw(raw,options);
      const result = new Uint16Array(expected.data.length);
      await developStrips(raw, async ({pair, y, count, lower, width, height}) => {
        const stride = 3*width;
        result.set(pair.subarray(0,count*stride),y*stride);
        result.set(pair.subarray(count*stride,(count+lower)*stride),(height-y-lower)*stride);
        return pair;
      }, options);
      assert.deepEqual(result, expected.data);
    }
  }
});

test('strip cancellation before decoding', async () => {
  await assert.rejects(decodeStrips(new ArrayBuffer(16), () => {}, {signal:AbortSignal.abort()}),
    {name:'AbortError'});
});

test('canvas writer matches sRGB rounding and limits the final dirty rectangle', async t => {
  const {canvasWriter} = await import('../index.js');
  const previous = globalThis.ImageData;
  t.after(() => {
    if (previous) globalThis.ImageData = previous;
    else delete globalThis.ImageData;
  });
  globalThis.ImageData = class {
    constructor(w,h) { this.data = new Uint8ClampedArray(w*h*4); }
  };
  const writes = [];
  const draw = canvasWriter({getContext:() => ({
    putImageData:(image,x,y,dx,dy,w,h) => writes.push([image,y,h])
  })});
  const data = Uint16Array.from({length:65536*3}, (_,i) => i/3);
  draw({width:1024,height:64,imageHeight:65,y:0,data});
  const expected = Uint8ClampedArray.from({length:65536}, (_,i) => {
    const v = i/65535;
    return 255*(v <= 0.0031308 ? 12.92*v : 1.055*v**(1/2.4)-0.055);
  });
  for (let i=0; i<65536; i++) assert.equal(writes[0][0].data[4*i],expected[i]);
  draw({width:1024,height:1,imageHeight:65,y:64,data:data.subarray(0,3072)});
  assert.equal(writes[0][0],writes[1][0]);
  assert.deepEqual(writes[1].slice(1),[64,1]);
});

test('sequence delivers full frames in order and bounds speculative reads', async () => {
  const blob = new Blob([readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3')]);
  const rows = [0,0];
  let height;
  await decodeSequence([blob,blob], async (frame, strip) => {
    if (frame === 1) assert.equal(rows[0], height);
    height = strip.imageHeight;
    rows[frame] += strip.height;
  }, {optics:false});
  assert.deepEqual(rows,[height,height]);
  let reads = 0;
  function* inputs() {
    while (reads < 5) { reads++; yield blob; }
  }
  await assert.rejects(decodeSequence(inputs(), () => { throw Error('stop'); }), /stop/);
  assert.equal(reads,2);
});

test('forward CRX rows preserve calibration, odd edges and optical displacement', async () => {
  const {developForward}=await import('../develop.js');
  const {developRaw}=await import('../index.js');
  for(const height of [2,3,33,127,129,256]) {
    const meta={width:23,height:height+2,activeArea:[1,1,21,height],
      gains:[1,1,1], matrix:[1,0,0,0,1,0,0,0,1], white:16383, black:100, pattern:'GBRG',
      toneSupported:true, profile:[0,0,0,1.001,0.999,-0.2,0,0,0.91]};
    const data=Uint16Array.from({length:meta.width*meta.height},(_,i)=>i*301%16384);
    for(const options of [{},{crop:false},{optics:false,look:'linear'}]) {
      const expected=developRaw({...meta,data},options);
      let offset=0;
      const actual=await developForward(meta,n=>{
        const start=offset;
        offset+=n*meta.width;
        return data.subarray(start,offset);
      },options,undefined,7);
      assert.equal(offset,data.length);
      assert.deepEqual(actual,expected);
    }
  }
});

test('CRX cursor delivers borrowed rows in order and survives reentrant decoding',async()=>{
  const {decodeCR3Rows,readMetadata}=await import('../index.js');
  const file=new Blob([readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3')]);
  const hash=createHash('sha256');
  let next=0;
  const info=await decodeCR3Rows(file,async({y,height,width,data})=>{
    if(!next) await readMetadata(file);
    assert.equal(next,y);
    assert.ok(height<=37);
    assert.equal(data.length,height*width*3);
    hash.update(data);
    next+=height;
  },{rows:37});
  assert.equal(info.height,next);
  assert.equal(hash.digest('hex'),'457d0e7461c62bb612bc98e314ea0911406692594661ed0eb53e184dbc2b97e0');
  await assert.rejects(decodeCR3Rows(file,()=>{},{rows:0}),RangeError);
  await assert.rejects(decodeCR3Rows(file,()=>{throw Error('cancel');}),/cancel/);
  await assert.rejects(decodeCR3Rows(file,()=>{},{signal:AbortSignal.abort()}),{name:'AbortError'});
});

test('forward sequence limits lookahead and awaits the previous frame',async()=>{
  const blob = new Blob([readFileSync('../canon-cr3-imageio/src/test/resources/samples/sample.cr3')]);
  const rows=[0,0];
  const options={streaming:true,rows:47};
  let height;
  await decodeSequence([blob,blob],async (frame,strip)=>{
    if(frame===1) assert.equal(rows[0],height);
    assert.equal(rows[frame],strip.y);
    assert.ok(strip.height<=47);
    height=strip.imageHeight;
    await Promise.resolve();
    rows[frame]+=strip.height;
  },options);
  assert.deepEqual(rows,[height,height]);
  let reads=0, closed=false;
  function* inputs() {
    try { while(reads<5) { reads++; yield blob; } }
    finally { closed=true; }
  }
  await assert.rejects(decodeSequence(inputs(),()=>{throw Error('stop');},options),/stop/);
  assert.equal(reads,2);
  assert.equal(closed,true);
});

test('worker range reader reuses nearby bytes, evicts older pages and checks short reads',async()=>{
  const {blobRanges}=await import('../engine.js');
  const bytes=new Int8Array(5*1024*1024);
  bytes[31]=-7;
  let loads=0;
  const blob={size:bytes.length,slice:(start,end)=>bytes.slice(start,end)};
  const read=blobRanges(blob,{readAsArrayBuffer(part){loads++; return part.buffer;}});
  assert.equal(read(31,32)[0],-7);
  assert.equal(read(30,32)[1],-7);
  assert.equal(loads,1);
  for(let i=1;i<=32;i++) read(i*131072,i*131072+1);
  assert.equal(read(31,32)[0],-7);
  assert.equal(loads,34);
  assert.equal(read(131071,131073).length,2);
  assert.throws(()=>read(-1,1),RangeError);
  const short=blobRanges(blob,{readAsArrayBuffer:()=>new ArrayBuffer(1)});
  assert.throws(()=>short(0,42),/Short CRX range/);
});
