import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { decodeCR3, decodeRaw, readMetadata, extractPreview, developRaw } from '../index.js';

function sample(name) {
  const dir = '../canon-cr3-imageio/src/test/resources/samples/';
  const b = readFileSync(dir + (name.startsWith('g5xm2-') ? 'research/' : '') + name);
  return b.buffer.slice(b.byteOffset, b.byteOffset + b.length);
}

for (const line of readFileSync('test/hashes.txt', 'utf8').trim().split('\n')) {
  const [name, expected] = line.split(' ');
  test('JVM sensor parity ' + name, async () => {
    const file = sample(name);
    const raw = await decodeRaw(file);
    assert.equal(raw.data.length, raw.width * raw.height);
    assert.ok(raw.bitDepth >= 12 && raw.bitDepth <= 16);
    assert.equal(createHash('sha256').update(raw.data).digest('hex'), expected);
    assert.ok(file.byteLength > 0);
  });
}

test('camera metadata, JPEG and full RGB16', async () => {
  const file = sample('sample.cr3');
  const info = await readMetadata(file);
  assert.match(info.cameraModel, /G5 X/i);
  assert.equal(info.iso, 400);
  const jpeg = await extractPreview(file);
  assert.deepEqual([...jpeg.slice(0, 2)], [255, 216]);
  const image = await decodeCR3(file);
  assert.deepEqual(image.metadata, info);
  assert.equal(image.bitDepth, 16);
  assert.equal(image.data.length, 3 * info.width * info.height);
  assert.ok(image.data.some(value => value > 255 && value % 257 !== 0));
});

test('reject invalid and truncated input', async () => {
  await assert.rejects(decodeRaw(new ArrayBuffer(4)));
  await assert.rejects(readMetadata(new ArrayBuffer(100)));
  await assert.rejects(decodeCR3(sample('sample.cr3').slice(0, 1024)));
});

test('all Bayer phases including reflected edges and exposure', () => {
  for (const pattern of ['RGGB', 'GRBG', 'BGGR', 'GBRG']) {
    const raw = { width: 2, height: 2, pattern, black: 100, white: 32867,
      gains: [1,1,1], matrix: [1,0,0,0,1,0,0,0,1],
      data: Uint16Array.from([...pattern].map(c => ({R:1100,G:2100,B:3100})[c])) };
    assert.deepEqual([...developRaw(raw).data], Array(4).fill([2000,4000,6000]).flat());
    assert.equal(developRaw(raw, {exposure: 1}).data[0], 4000);
    assert.throws(() => developRaw(raw, {white: 100}));
  }
});
