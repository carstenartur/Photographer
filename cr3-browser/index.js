export { developRaw, renderPreview } from './develop.js';

async function run(operation, input, options) {
  const blob = typeof Blob !== 'undefined' && input instanceof Blob;
  if (!blob && !(input instanceof ArrayBuffer)) throw new TypeError('Expected an ArrayBuffer');
  const size = blob ? input.size : input.byteLength;
  if (size < 16 || size > 128 * 1024 * 1024) throw RangeError('Invalid CR3 size');
  if (typeof Worker === 'undefined') {
    return (await import('./engine.js')).execute(operation, blob ? await input.arrayBuffer() : input, options);
  }
  const worker = new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });
  try {
    return await new Promise((resolve, reject) => {
      worker.onmessage = ({ data }) => data.error ? reject(Error(data.error)) : resolve(data.value);
      worker.onerror = event => reject(Error(event.message || 'CR3 worker failed'));
      worker.onmessageerror = () => reject(Error('Invalid CR3 worker response'));
      worker.postMessage({ operation, input, options });
    });
  } finally {
    worker.terminate();
  }
}

export const decodeCR3 = (file, options) => run('rgb', file, options);
export const decodeRaw = file => run('raw', file);
export const readMetadata = file => run('metadata', file);
export const extractPreview = file => run('preview', file);
export const decodePreview = (file, options) => run('quick', file, options);
