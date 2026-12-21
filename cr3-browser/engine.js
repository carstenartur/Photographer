import { load } from './dist/classes.wasm-runtime.js';
import { developForward, developRaw, developCells, developStrips } from './develop.js';

let runtime;
async function initialize() {
  const url = new URL('./dist/classes.wasm', import.meta.url);
  const bytes = url.protocol === 'file:' && typeof process !== 'undefined'
    ? await (await import('node:fs/promises')).readFile(url)
    : await (await fetch(url)).arrayBuffer();
  return (await load(bytes)).exports;
}

export async function execute(operation, input, options, consume) {
  if (operation.startsWith('cr2')) {
    const {processCR2} = await import('./cr2.js');
    if (operation==='cr2Strips') return developStrips(await processCR2('cr2Raw',input),consume,options);
    return processCR2(operation,input,options);
  }
  if (operation.startsWith('dng')) {
    const {processDNG} = await import('./dng.js');
    if (operation==='dngStrips') return developStrips(await processDNG('dngRaw',input),consume,options);
    return processDNG(operation,input,options);
  }
  const api = await (runtime ??= initialize());
  const blob = typeof Blob !== 'undefined' && input instanceof Blob;
  const file = blob ? null : input instanceof Int8Array ? input : new Int8Array(input);
  if (operation === 'preview') {
    const jpeg = api.preview(file);
    if (api.error()) throw Error(api.error());
    if (jpeg[0] !== -1 || jpeg[1] !== -40) throw Error('Invalid embedded JPEG');
    return new Uint8Array(jpeg.buffer, jpeg.byteOffset, jpeg.length);
  }
  const edge = operation === 'quick' ? (options?.maxEdge ?? 1600) : 0;
  if (operation === 'quick' && (!Number.isInteger(edge) || edge < 1 || edge > 8192))
    throw RangeError('maxEdge must be between 1 and 8192');
  const partition = operation === 'partition' ? options : null;
  // A full RGB16 result already owns the output frame. For in-memory files
  // the bulk path avoids repeated Wasm transfers across the JS boundary.
  const forward = operation==='rows' || (operation==='rgb' && blob);
  const pixels = blob ? api.sensorRanges(input.size, blobRanges(input, new FileReaderSync()))
    : api.sensor(file, operation === 'metadata', edge,
    partition?.part ?? 0, forward ? -1 : operation === 'directory' ? 0 : partition?.parts ?? 1, partition?.output ?? null);
  if (api.error()) throw Error(api.error());
  const [header, grid] = api.metadata().split(';');
  const fields = header.split(',');
  const [width, height, bitDepth, , frames, iso, orientation, black, white] = fields.map(Number);
  const metadata = { width, height, bitDepth, pattern: fields[3], frames, iso, orientation,
    cameraModel: api.model(), black, white, gains: fields.slice(9,12).map(Number),
    matrix: fields.slice(12,21).map(Number), activeArea: fields.slice(21,25).map(Number),
    pictureStyle: Number(fields[25]), toneSupported: fields[26] === 'true',
    focalLengthMm: Number(fields[27]), lensModel: api.lens(),
    profile: fields.length === 37 ? fields.slice(28).map(Number) : null };
  if (forward) {
    const rows=api.takeRows();
    return developForward(metadata,n=>{
      const band=rows(n);
      if(!band) throw Error(api.error() || 'CRX decode failed');
      return band;
    },options,consume,operation==='rows'?options?.rows:undefined);
  }
  if (operation === 'directory') return {metadata,planes:api.planes()};
  if (operation === 'metadata') return metadata;
  const raw = { ...metadata, data: new Uint16Array(pixels.buffer, pixels.byteOffset, pixels.length) };
  if (operation === 'strips') return developStrips(raw, consume, options);
  if (grid) {
    const [cols, rows] = grid.split(',').map(Number);
    return developCells(raw, cols, rows, options);
  }
  return operation === 'raw' || operation === 'partition' ? raw : developRaw(raw, options);
}

// Worker-only synchronous I/O for the seekable TeaVM codec. Independent
// entropy streams revisit distant pages, so keep a bounded LRU per input.
export function blobRanges(blob, reader) {
  const size = 128 * 1024, pages = new Map();
  return (start, end) => {
    if (start < 0 || end < start || end > blob.size) throw RangeError('Invalid CRX range');
    const base = Math.floor(start / size) * size;
    if (end > base + size) return read(start, end);
    let bytes = pages.get(base);
    if (bytes) pages.delete(base);
    else {
      bytes = read(base, Math.min(base + size, blob.size));
      if (pages.size >= 32) pages.delete(pages.keys().next().value);
    }
    pages.set(base, bytes);
    return bytes.subarray(start-base, end-base);
  };

  function read(start, end) {
    const bytes = new Int8Array(reader.readAsArrayBuffer(blob.slice(start,end)));
    if (bytes.length !== end-start) throw Error('Short CRX range');
    return bytes;
  }
}
