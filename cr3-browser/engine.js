import { load } from './dist/classes.wasm-runtime.js';
import { developRaw } from './develop.js';

let runtime;
async function initialize() {
  const url = new URL('./dist/classes.wasm', import.meta.url);
  const bytes = url.protocol === 'file:' && typeof process !== 'undefined'
    ? await (await import('node:fs/promises')).readFile(url)
    : await (await fetch(url)).arrayBuffer();
  return (await load(bytes)).exports;
}

export async function execute(operation, input, options) {
  const api = await (runtime ??= initialize());
  const file = new Int8Array(input);
  if (operation === 'preview') {
    const jpeg = api.preview(file);
    if (api.error()) throw Error(api.error());
    if (jpeg[0] !== -1 || jpeg[1] !== -40) throw Error('Invalid embedded JPEG');
    return new Uint8Array(jpeg.buffer, jpeg.byteOffset, jpeg.length);
  }
  const pixels = api.sensor(file, operation === 'metadata');
  if (api.error()) throw Error(api.error());
  const fields = api.metadata().split(',');
  const [width, height, bitDepth, , frames, iso, orientation, black, white] = fields.map(Number);
  const metadata = { width, height, bitDepth, pattern: fields[3], frames, iso, orientation,
    cameraModel: api.model(), black, white, gains: fields.slice(9,12).map(Number),
    matrix: fields.slice(12).map(Number) };
  if (operation === 'metadata') return metadata;
  const raw = { ...metadata, data: new Uint16Array(pixels.buffer, pixels.byteOffset, pixels.length) };
  return operation === 'raw' ? raw : developRaw(raw, options);
}
