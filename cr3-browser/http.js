const LIMIT = 128 * 1024 * 1024;
const HEADER = 24 * 1024;
const SEARCH = 512 * 1024;
const JPEG_LIMIT = 8 * 1024 * 1024;

// Walk only known Canon containers. Never search arbitrary payloads for SOI.
function locate(bytes, total, kind) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.length);
  const word = i => view.getUint32(i);
  const text = i => String.fromCharCode(...bytes.subarray(i, i + 4));
  if (bytes.length < 16 || text(4) !== 'ftyp' || text(8) !== 'crx ') throw Error('Invalid CR3');
  function walk(i, end, depth) {
    while (i + 8 <= end && i < SEARCH) {
      if (i + 8 > bytes.length) return {need: i + 64};
      const size = word(i), tag = text(i + 4);
      if (tag === 'mdat' || size === 1 || size === 0) return null;
      if (size < 8 || i + size > end) throw Error('Invalid box length');
      if (tag === kind || tag === 'uuid') {
        if (size < 24) throw Error('Invalid box header');
        if (i + 24 > bytes.length) return {need: i + 24};
        if (tag === kind) {
          const length = word(i + (kind === 'THMB' ? 16 : 20));
          if (length < 4 || length > JPEG_LIMIT || length > size - 24) throw Error('Invalid JPEG size');
          return {start: i + 24, end: i + 24 + length};
        }
      }
      let skip = 0;
      if (tag === 'moov') skip = 8;
      if (tag === 'uuid' && word(i + 8) === 0x85c0b687 && word(i + 12) === 0x820f11e0 &&
          word(i + 16) === 0x8111f4ce && word(i + 20) === 0x462b6a48) skip = 24;
      if (tag === 'uuid' && word(i + 8) === 0xeaf42b5e && word(i + 12) === 0x1c984b88 &&
          word(i + 16) === 0xb9fbb7dc && word(i + 20) === 0x406e4d16) skip = 32;
      if (skip && depth < 3) {
        const match = walk(i + skip, i + size, depth + 1);
        if (match) return match;
      }
      i += size;
    }
    return null;
  }
  return walk(0, total, 0);
}

async function body(response, limit) {
  const reader = response.body.getReader();
  const parts = [];
  let size = 0;
  for (;;) {
    const {value, done} = await reader.read();
    if (done) return new Blob(parts);
    size += value.length;
    if (size > limit) {
      await reader.cancel();
      throw RangeError('Oversized response');
    }
    parts.push(value);
  }
}

export function openCR3(src, {signal, allowFull = false} = {}) {
  const url = new URL(src, globalThis.document?.baseURI);
  if (!['http:', 'https:'].includes(url.protocol)) throw TypeError('Expected HTTP(S)');
  let data = new Blob(), total, version, transferred = 0, queue = Promise.resolve();
  function serial(task) {
    const result = queue.then(task);
    queue = result.catch(() => {});
    return result;
  }

  async function extend(target, full = false) {
    signal?.throwIfAborted();
    const start = data.size;
    const end = Math.min(target, total ?? LIMIT);
    if (start >= end) return;
    const response = await fetch(url, {signal, headers: {Range: 'bytes=' + start + '-' + (end - 1)}});
    const fail = reason => {
      response.body?.cancel().catch(() => {});
      throw Error(reason);
    };
    const h = response.headers;
    const id = h.get('ETag') || h.get('Last-Modified');
    if (start && id !== version) fail('CR3 changed');
    const partial = response.status === 206;
    let length;
    if (partial) {
      const m = /^bytes (\d+)-(\d+)\/(\d+)$/.exec(h.get('Content-Range'));
      if (!m || +m[1] !== start || +m[3] < 16 || +m[3] > LIMIT ||
          (total && total !== +m[3]) || +m[2] !== Math.min(end, +m[3]) - 1) fail('Invalid Content-Range');
      total = +m[3];
      length = +m[2] + 1 - start;
    } else if (response.status === 200) {
      if (!allowFull && !full) fail('Server ignores Range');
      length = total;
    } else fail('HTTP ' + response.status);
    if (Number(h.get('Content-Length')) > (length ?? LIMIT)) fail('Oversized CR3');
    const chunk = await body(response, length ?? LIMIT);
    if ((length && chunk.size !== length) || (!partial && chunk.size < 16)) throw Error('Truncated response');
    transferred += chunk.size;
    version = id;
    data = partial ? new Blob([data, chunk]) : chunk;
    total ??= data.size;
  }

  async function jpeg(kind) {
    await extend(HEADER);
    for (;;) {
      const bytes = new Uint8Array(await data.slice(0, SEARCH + 64).arrayBuffer());
      const box = locate(bytes, total, kind);
      if (!box) return null;
      if (box.need) {
        if (kind === 'THMB' || data.size >= total) return null;
        await extend(Math.max(box.need, data.size + 32768));
        continue;
      }
      await extend(box.end);
      const image = data.slice(box.start, box.end, 'image/jpeg');
      if (new DataView(await image.slice(0, 2).arrayBuffer()).getUint16(0) !== 0xffd8) throw Error('Invalid JPEG');
      return image;
    }
  }
  return {
    get size() { return total; },
    get bytes() { return transferred; },
    thumbnail: () => serial(() => jpeg('THMB')),
    preview: () => serial(() => jpeg('PRVW')),
    file: () => serial(async () => { await extend(LIMIT, true); return data; })
  };
}
