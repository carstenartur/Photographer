import {sensorRows, settings, lookTable} from './develop.js';
import {geometry, peakCurve} from './optics.js';

async function loadKernel() {
  const url = new URL('./dist/render.wasm', import.meta.url);
  const bytes = url.protocol === 'file:' && typeof process !== 'undefined'
    ? await (await import('node:fs/promises')).readFile(url)
    : await (await fetch(url)).arrayBuffer();
  return WebAssembly.validate(bytes) ? WebAssembly.compile(bytes) : null;
}

let scratch, kernel, idle, queue = Promise.resolve();
const pool = [];
function close() {
  scratch = null;
  for (const worker of pool.splice(0)) worker.terminate();
}

// Only one image owns the pool at a time. Never retain a frame in an idle worker.
function send(index, message) {
  const worker = pool[index];
  return new Promise((resolve, reject) => {
    const done = ({value, error}) => error ? reject(Error(error)) : resolve(value);
    if (worker.once) {
      worker.once('message', done);
      worker.once('error', reject);
      worker.once('exit', code => reject(Error('CR3 worker exited: '+code)));
    } else {
      worker.onmessage = event => done(event.data);
      worker.onerror = event => reject(Error(event.message));
      worker.onmessageerror = () => reject(Error('Invalid CR3 worker response'));
    }
    worker.postMessage(message);
  }).finally(() => {
    if (worker.once) {
      for (const event of ['message','error','exit']) worker.removeAllListeners(event);
    } else worker.onmessage = worker.onerror = worker.onmessageerror = null;
  });
}

export function parallel(operation, file, options) {
  const run = queue.then(async () => {
    clearTimeout(idle);
    try {
      const module = await (kernel ??= loadKernel());
      if (!module) return null;
      const WorkerClass = globalThis.Worker ?? (await import('node:worker_threads')).Worker;
      while (pool.length < options.workers)
        pool.push(new WorkerClass(new URL('./partition.js', import.meta.url), {type:'module'}));
      return await processFrame(operation, file, options, module);
    } catch (error) {
      close();
      throw error;
    } finally {
      idle = setTimeout(close, 5000);
      idle.unref?.();
      for (const worker of pool) worker.unref?.();
    }
  });
  queue = run.then(() => {}, () => {});
  return run;
}

async function processFrame(operation, file, options, module) {
  const parts = options.workers;
  for (const worker of pool) worker.ref?.();
  const fileStart = 65536; // reserve the module's static page
  const pages = bytes => Math.ceil(bytes/65536);
  const fresh = !scratch;
  const memory = scratch ??= new WebAssembly.Memory({shared:true,initial:1,maximum:16384});
  if (fresh) new WebAssembly.Instance(module,{env:{memory}}).exports.initializeRice();
  function ensure(bytes) {
    const extra = pages(bytes)-memory.buffer.byteLength/65536;
    if (extra > 0) memory.grow(extra);
  }
  const src = fileStart + Math.ceil(file.byteLength/8)*8;
  ensure(src);
  const input = new Int8Array(memory.buffer,fileStart,file.byteLength);
  input.set(new Int8Array(file));
  const {metadata:meta,planes} = await send(0,{task:'directory',input});
  const size = meta.width*meta.height;
  ensure(src+2*size);
  const raw = {...meta,data:new Uint16Array(memory.buffer,src,size)};
  const each = create => Promise.all(Array.from({length:parts},(_,i) => send(i,create(i))));
  if (planes) {
    const jobs = Array.from({length:parts}, () => []);
    for (let i=0; i<planes.length; i+=5) {
      const [offset,length,x,y,columns] = planes.subarray(i,i+5);
      jobs[(i/5)%parts].push([fileStart+offset,length,src+2*(y*meta.width+x),
        columns,meta.height/2,4*meta.width]);
    }
    await each(part => ({task:'lossless',memory,module,args:jobs[part]}));
  } else {
    await each(part => ({task:'decode',input,memory,part,parts,args:[src,size]}));
  }
  if (operation === 'raw') return {...meta,data:raw.data.slice()};

  const {w,h,left,top,m,black,redSite} = sensorRows(raw,options);
  const {corrected,toned,shading} = settings(w,h,meta,options);
  const optics = corrected && geometry(w,h,meta.profile,shading);
  const table = toned && (lookTable(meta,options) ?? peakCurve());
  // Reuse the Bayer space for channel caches after the row barrier.
  const cacheBytes = corrected ? 4*optics.capacity : 0;
  let cursor = Math.max(src+2*size,fileStart+Math.min(parts,3)*cacheBytes);
  const tables = [];
  function reserve(array) {
    cursor = Math.ceil(cursor/8)*8;
    tables.push([cursor,array]);
    cursor += array.byteLength;
    return cursor-array.byteLength;
  }
  const matrix = reserve(Float64Array.from(m));
  const maps = corrected && [optics.offsets,optics.x2,optics.y2,optics.gain,optics.scale].map(reserve);
  const lut = toned && reserve(table);
  const dst = cursor;
  ensure(dst+6*w*h);
  for (const [offset,array] of tables) new array.constructor(memory.buffer,offset,array.length).set(array);
  const row = i => Math.floor(h*i/parts);
  const phase = redSite ^ (left&1) ^ ((top&1)<<1);
  await each(i => ({task:'render',module,memory,args:[
    src+2*(left+top*meta.width),2*meta.width,dst,w,h,phase,black,matrix,row(i),row(i+1),corrected ? 0 : lut,table instanceof Float64Array]}));
  if (corrected) {
    const chroma = [meta.profile[3],1,meta.profile[4]];
    await Promise.all(chroma.slice(0,parts).map(async (_,band) => {
      for (let c=band; c<3; c+=parts)
        await send(band,{task:'correct',module,memory,args:[
          dst+2*c,w,h,chroma[c],fileStart+band*cacheBytes,...maps,Math.min(h,optics.future)]});
    }));
  }
  if (corrected && toned) await each(i => ({task:'tone',module,memory,args:[
    dst+6*w*row(i),dst+6*w*row(i+1),lut,table instanceof Float64Array]}));
  const data = new Uint16Array(memory.buffer,dst,3*w*h).slice();
  return {width:w,height:h,data,bitDepth:16,metadata:meta,corrected,toned};
}
