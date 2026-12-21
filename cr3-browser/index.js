import {checkTransfer, srgb16Table} from './develop.js';
import {cr2Options} from './cr2.js';
export { developRaw, renderPreview, canvasWriter } from './develop.js';

async function run(operation, input, options, consume, signal, destination) {
  signal?.throwIfAborted();
  const blob = typeof Blob !== 'undefined' && input instanceof Blob;
  if (!blob && !(input instanceof ArrayBuffer)) throw new TypeError('Expected an ArrayBuffer');
  const size = blob ? input.size : input.byteLength;
  if (size < 16 || size > 128 * 1024 * 1024) throw RangeError('Invalid RAW size');
  if ((operation === 'rgb' || operation === 'raw') && options?.workers !== undefined) {
    const count = options.workers;
    if (![1,2,4].includes(count)) throw RangeError('Expected 1, 2 or 4 workers');
    if (count > 1 && typeof SharedArrayBuffer !== 'undefined') {
      const {parallel, supportsParallel} = await import('./parallel.js');
      if (await supportsParallel()) {
        const frame = parallel(operation, input, {...options, workers:count}, destination);
        input = null;
        return frame;
      }
    }
  }
  if (destination) {
    // The fallback transfers only borrowed strips, never the caller's buffer.
    const info = await decodeCR3Rows(input, ({width, imageHeight, y, data}) => {
      if (destination.length !== 3*width*imageHeight) throw RangeError('Expected exactly width * height * 3 RGB16 samples');
      destination.set(data, y*3*width);
    }, options);
    return {...info, data:destination};
  }
  if (typeof Worker === 'undefined') {
    return (await import('./engine.js')).execute(operation, blob && !operation.startsWith('cr2') ? await input.arrayBuffer() : input, options, consume);
  }
  // Release the Wasm heap and compressed input before allocating lens
  // rows and the output canvas. Transfer only the Bayer mosaic.
  const raw = operation === 'strips' || operation === 'dngStrips' || operation === 'cr2Strips'
    ? await run(operation==='strips'?'raw':operation==='cr2Strips'?'cr2Raw':'dngRaw', input, undefined, undefined, signal) : null;
  return workerRun(operation, input, options, consume, signal, raw);
}

async function workerRun(operation, input, options, consume, signal, raw) {
  signal?.throwIfAborted();
  const worker = new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });
  let cancel;
  try {
    return await new Promise((resolve, reject) => {
      cancel = () => reject(signal.reason);
      signal?.addEventListener('abort', cancel, {once:true});
      worker.onmessage = async ({data}) => {
        if (data.error) return reject(Error(data.error));
        if (!data.strip) return resolve(data.value);
        try {
          const pair = await consume(data.strip);
          worker.postMessage({pair}, [pair.buffer]);
        } catch (error) { reject(error); }
      };
      worker.onerror = event => reject(Error(event.message || 'CR3 worker failed'));
      worker.onmessageerror = () => reject(Error('Invalid CR3 worker response'));
      if (raw) worker.postMessage({raw, options}, [raw.data.buffer]);
      else worker.postMessage({ operation, input, options });
    });
  } finally {
    signal?.removeEventListener('abort', cancel);
    worker.terminate();
  }
}

async function fullRgb(file, options, destination) {
  checkTransfer(options?.transfer);
  const pending = run('rgb', file, options, undefined, undefined, destination);
  // The decoder owns the input lifetime. Avoid retaining a second reference
  // across the await while the worker pipeline allocates the RGB image.
  file = null;
  const image = await pending;
  // Scalar fallback and borrowed strips return linear-light samples.
  if (options?.transfer === 'srgb' && image.transfer !== 'srgb') {
    const lut = srgb16Table(), data = image.data;
    for (let i=0; i<data.length; ++i) data[i] = lut[data[i]];
    image.transfer = 'srgb';
  }
  return image;
}

export const decodeCR3 = (file, options) => fullRgb(file, options);
export async function decodeCR3Into(file, destination, options) {
  if (!(destination instanceof Uint16Array)) throw TypeError('Expected a Uint16Array destination');
  if (destination.buffer === file) throw TypeError('Input and destination must not alias');
  return fullRgb(file, options, destination);
}
export const decodeRaw = (file, options) => run('raw', file, options);
export const readMetadata = file => run('metadata', file);
export const extractPreview = file => run('preview', file);
export const decodePreview = (file, options) => run('quick', file, options);

// onStrip borrows a view until its promise settles. The bottom strip has
// increasing row order within it, and can be shorter at an odd center row.
export {readDNGMetadata, extractDNGPreview, openDNG} from './dng.js';
export const decodeDNGRaw = file => run('dngRaw',file);
export const decodeDNG = (file, options) => run('dngRGB',file,options);
export const decodeDNGPreview = (file, options) => run('dngQuick',file,options);
export const decodeDNGStrips = (file, onStrip, options) =>
  strips('dngStrips',file,onStrip,{look:'natural',...options});
// Forward-only CRX cursor. The consumer may yield before the next band is decoded.
export const decodeCR3Rows = (file,onStrip,options) => strips('rows',file,onStrip,options);
export const decodeStrips = (file, onStrip, options) => strips('strips',file,onStrip,options);

async function strips(operation, file, onStrip, {signal, ...options} = {}, raw) {
  if (typeof onStrip !== 'function') throw TypeError('Expected a strip consumer');
  const consume = async ({pair, y, count, lower, width, height}) => {
    const split = count*width*3;
    signal?.throwIfAborted();
    await onStrip({width, height:count, y, imageHeight:height, data:pair.subarray(0, split)});
    signal?.throwIfAborted();
    if (lower) await onStrip({width, height:lower, y:height-y-lower, imageHeight:height,
      data:pair.subarray(split, split+lower*width*3)});
    signal?.throwIfAborted();
    return pair;
  };
  if (raw && typeof Worker === 'undefined')
    return (await import('./develop.js')).developStrips(raw,consume,options);
  return raw ? workerRun(operation,file,options,consume,signal,raw)
    : run(operation,file,options,consume,signal);
}

// A single speculative read bounds the queue even when a consumer stalls.
export async function decodeSequence(files, onStrip, {signal, streaming = false, ...options} = {}) {
  if (typeof onStrip !== 'function') throw TypeError('Expected a strip consumer');
  signal?.throwIfAborted();
  const stop = new AbortController();
  const active = signal ? AbortSignal.any([signal,stop.signal]) : stop.signal;
  const inputs = files[Symbol.iterator]();
  if (streaming) {
    // A worker can prepare the first band of the next capture, but cannot
    // reuse its buffer until the preceding frame has finished delivery.
    let queued;
    function start(frame) {
      active.throwIfAborted();
      const item = inputs.next();
      if (item.done) return null;
      let release;
      const ready = new Promise(resolve => { release = resolve; });
      const done = decodeCR3Rows(item.value, async strip => {
        await ready;
        active.throwIfAborted();
        await onStrip(frame, strip);
      }, {...options, signal:active});
      done.catch(() => {}); // observed below, including during cancellation
      return {done, release};
    }
    try {
      queued = start(0);
      for (let frame=1; queued; frame++) {
        const current = queued;
        queued = start(frame);
        current.release();
        await current.done;
      }
    } finally {
      stop.abort();
      if (queued) {
        queued.release();
        await queued.done.catch(() => {});
        inputs.return?.();
      }
    }
    return;
  }
  function read() {
    active.throwIfAborted();
    const item = inputs.next();
    if (item.done) return null;
    // In browsers the regular raw worker runs independently of the strip worker.
    const pool = typeof Worker === 'undefined' ? {workers:2} : undefined;
    const pending = run('raw',item.value,pool,undefined,active);
    pending.catch(() => {}); // observed below even if the current consumer fails
    return pending;
  }
  let pending;
  try {
    pending = read();
    for (let frame=0; pending; frame++) {
      const raw = await pending;
      pending = read();
      await strips('strips',null,strip => onStrip(frame,strip),{...options,signal:active},raw);
    }
  } finally {
    stop.abort();
    if (pending) {
      inputs.return?.();
      await pending.catch(() => {});
    }
  }
}

export {decodeCR2Segments,decodeCR2RawInto,openCR2,readCR2Metadata,extractCR2Preview} from './cr2.js';
export const decodeCR2Raw = file => run('cr2Raw',file);
export const decodeCR2 = (file,options) => run('cr2RGB',file,options);
export const decodeCR2Preview = (file,options) => run('cr2Quick',file,options);
export const decodeCR2Strips = (file,onStrip,options) =>
  strips('cr2Strips',file,onStrip,cr2Options(options));
