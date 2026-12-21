// Node-only entry point. Read directly into the worker pool's private copy.
// Open the file inside the queue so queued imports hold no descriptors.
import {open} from 'node:fs/promises';
import {checkTransfer} from './develop.js';
import {parallel} from './parallel.js';

export async function decodeCR3File(path, {destination, workers = 4, ...options} = {}) {
  checkTransfer(options.transfer);
  if (typeof path !== 'string' && !(path instanceof URL)) throw TypeError('Expected a file path or URL');
  if (destination !== undefined && !(destination instanceof Uint16Array))
    throw TypeError('Expected a Uint16Array destination');
  if (workers !== 2 && workers !== 4) throw RangeError('Expected 2 or 4 workers');
  if (typeof SharedArrayBuffer === 'undefined') throw Error('Shared memory required');
  const read = async allocate => {
    const file = await open(path, 'r');
    try {
      const stat = await file.stat();
      const size = stat.size;
      if (!stat.isFile() || size < 16 || size > 128 * 1024 * 1024) throw RangeError('Invalid RAW size');
      const target = allocate(size);
      for (let offset = 0; offset < size;) {
        const {bytesRead} = await file.read(target, offset, size-offset, offset);
        if (!bytesRead) throw Error('Short CR3 read');
        offset += bytesRead;
      }
    } finally {
      await file.close();
    }
  };
  const result = await parallel('rgb', read, {...options, workers}, destination);
  if (!result) throw Error('WebAssembly SIMD required');
  return result;
}
