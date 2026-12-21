import {sensorRows, settings, lookTable, srgb16Table} from './develop.js';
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
const localWorker = typeof globalThis.Worker === 'undefined' && typeof process !== 'undefined' && !!process.versions?.node;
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

export function parallel(operation, file, options, destination) {
  const run = queue.then(async () => {
    clearTimeout(idle);
    try {
      const module = await (kernel ??= loadKernel());
      if (!module) return null;
      const WorkerClass = globalThis.Worker ?? (await import('node:worker_threads')).Worker;
      const count = options.workers - (localWorker ? 1 : 0);
      while (pool.length < count)
        pool.push(new WorkerClass(new URL('./partition.js', import.meta.url), {type:'module'}));
      return await processFrame(operation, file, options, module, destination);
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

async function processFrame(operation, file, options, module, destination) {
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
  let src, input;
  function allocateInput(size) {
    src = fileStart + Math.ceil(size/8)*8;
    ensure(src);
    input = new Int8Array(memory.buffer,fileStart,size);
    return input;
  }
  if (typeof file === 'function') await file(allocateInput);
  else if (typeof Blob !== 'undefined' && file instanceof Blob) {
    // Limit temporary storage for File-backed inputs. Only the current slice
    // needs to coexist with the shared compressed bytes.
    const dest = allocateInput(file.size);
    const chunk = 4 * 1024 * 1024;
    for (let i=0; i<file.size; i+=chunk) {
      const slice = await file.slice(i,i+chunk).arrayBuffer();
      if (slice.byteLength !== Math.min(chunk,file.size-i)) throw Error('Short CR3 read');
      dest.set(new Int8Array(slice),i);
    }
  }
  else allocateInput(file.byteLength).set(new Int8Array(file));
  const {metadata:meta,planes} = await send(0,{task:'directory',input});
  const size = meta.width*meta.height;
  ensure(src+2*size);
  const raw = {...meta,data:new Uint16Array(memory.buffer,src,size)};
  // For Node imports let the caller run the last lossless partition
  // after dispatching the others. Keep browser UI threads free of this work.
  const local = localWorker && planes &&
    new WebAssembly.Instance(module,{env:{memory}}).exports;
  if (!local && pool.length < parts) {
    // The fallback codec requires a separate TeaVM runtime per partition.
    const {Worker} = await import('node:worker_threads');
    pool.push(new Worker(new URL('./partition.js',import.meta.url),{type:'module'}));
  }
  const each = create => Promise.all(Array.from({length:parts},async (_,i) => {
    const message = create(i);
    if (!local || i !== parts-1) return send(i,message);
    if (message.task === 'lossless') {
      for (const plane of message.args) local.lossless(...plane);
    } else local[message.task](...message.args);
  }));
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
  const half = Math.ceil(h/2);
  if (destination && destination.length !== 3*w*h) throw RangeError('Expected exactly width * height * 3 RGB16 samples');
  const optics = corrected && geometry(w,h,meta.profile,shading);
  // Short mirrored bands reduce the live radiance ring and leave more
  // room for the output and transfer tables in the spent input area.
  const span = Math.min(half,corrected ? 48 : 192);
  const table = toned && (lookTable(meta,options) ?? peakCurve());
  // After entropy decoding the compressed bytes are dead. Keep the
  // Bayer plane live until the last pair of strips has been rendered.
  let unused = fileStart, cursor = src+8*Math.ceil(size/4);
  function allocate(bytes) {
    // All clients overwrite their slots before reading them. Only reuse
    // storage on the compressed side of the still-live sensor plane.
    const aligned = Math.ceil(bytes/8)*8;
    if (unused+aligned <= src) {
      unused += aligned;
      return unused-aligned;
    }
    cursor += aligned;
    return cursor-aligned;
  }
  const bands = planBands(w,h,meta.profile,optics,span);
  const caches = corrected && Array.from({length:3}, () => allocate(4*optics.capacity));
  const dst = allocate(12*w*span);
  const tables = [];
  function reserve(array) {
    const offset = allocate(array.byteLength);
    tables.push([offset,array]);
    return offset;
  }
  const matrix = reserve(Float64Array.from(m));
  const maps = corrected && [optics.offsets,optics.x2,optics.y2,optics.gain,optics.scale].map(reserve);
  const lut = toned && reserve(table);
  const transfer = options.transfer === 'srgb' ? reserve(srgb16Table()) : 0;
  ensure(cursor);
  for (const [offset,array] of tables) new array.constructor(memory.buffer,offset,array.length).set(array);
  const phase = redSite ^ (left&1) ^ ((top&1)<<1);
  const data = destination ?? new Uint16Array(3*w*h);
  const band = new Uint16Array(memory.buffer,dst,6*w*span);
  const rings = corrected ? [...maps.slice(0,4),...caches] : [];
  for (const {first,end,next,limit} of bands) {
    for (let from=next; from<limit; from+=span) {
      const until = Math.min(limit,from+span);
      await each(i => {
        const bottom = i >= parts/2;
        const split = j => from+Math.floor((until-from)*j*2/parts);
        const j = i%(parts/2);
        const a = bottom ? Math.max(half,h-split(j+1)) : split(j);
        const b = bottom ? h-split(j) : split(j+1);
        const offset = bottom ? 2*span-h+from : -from;
        // Lossless jobs already installed this frame's kernel on every worker.
        const init = !planes && first === 0 && from === next ? {module,memory} : {};
        return {task:'render',...init,args:[
          src+2*(left+top*meta.width),2*meta.width,dst+6*w*offset,w,h,phase,black,matrix,
          a,b,corrected ? 0 : lut,table instanceof Float64Array,corrected ? 0 : transfer,...rings]};
      });
    }
    const count = end-first, lower = Math.min(count,h-first-half);
    if (corrected) await each(i => {
      const split = j => first+Math.floor(count*j/parts);
      return {task:'correct',args:[dst,w,h,meta.profile[3],meta.profile[4],...caches,
        maps[0],maps[1],maps[2],maps[4],first,split(i),split(i+1),span,lut,table instanceof Float64Array,transfer]};
    });
    data.set(band.subarray(0,3*w*count),3*w*first);
    data.set(band.subarray(3*w*(2*span-lower)),3*w*(h-first-lower));
  }
  return {width:w,height:h,data,bitDepth:16,metadata:meta,corrected,toned,
    ...(transfer ? {transfer:'srgb'} : {})};
}

// Bound the source rows separately for each mirrored output band. Linear
// interpolation cannot exceed the extrema of the enclosing radial knots.
export function planBands(w,h,profile,optics,span) {
  const half = Math.ceil(h/2), cy = (h-1)/2;
  const bands = [];
  let rows = 0, previousStart = 0, previousLimit = 0;
  for (let first=0; first<half; first+=span) {
    const end = Math.min(half,first+span);
    let start = first, limit = end;
    if (optics) {
      const {scale,x2,y2} = optics;
      const last = Math.min(scale.length-1,Math.ceil(y2[first]+x2[0]));
      let lo = Infinity, hi = -Infinity;
      for (let i=Math.floor(y2[end-1]); i<=last; i++) {
        lo = Math.min(lo,scale[i]);
        hi = Math.max(hi,scale[i]);
      }
      // Include both interpolation taps and round outwards at integer edges.
      const far = hi * Math.max(1,profile[3],profile[4]);
      const near = lo * Math.min(1,profile[3],profile[4]);
      start = Math.max(0,Math.floor(cy-(cy-first)*far)-1);
      limit = Math.min(half,Math.ceil(cy-(cy-end+1)*near)+2);
      rows = Math.max(rows,limit-start);
    }
    const next = start >= previousStart ? Math.max(start,previousLimit) : start;
    bands.push({first,end,next,limit});
    previousStart = start;
    previousLimit = limit;
  }
  if (optics) {
    optics.capacity = 2*w*rows;
    for (let y=0; y<half; y++) {
      optics.offsets[y] = (y%rows)*2*w;
      if (y !== h-1-y) optics.offsets[h-1-y] = optics.offsets[y]+w;
    }
  }
  return bands;
}
