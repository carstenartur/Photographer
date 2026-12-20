import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { decodePreview, decodeCR3, decodeRaw, readMetadata, extractPreview, developRaw } from '../index.js';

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
  assert.equal(createHash('sha256').update(image.data).digest('hex'),
    '457d0e7461c62bb612bc98e314ea0911406692594661ed0eb53e184dbc2b97e0');
  assert.deepEqual(info.activeArea, [120,28,5496,3668]);
  assert.ok(image.toned && image.corrected);
  assert.equal(image.data.length, 3 * 5496 * 3668);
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

test('sampled RAW preview agrees with sensor cells across tile boundaries', async () => {
  const file = sample('sample.cr3');
  const raw = await decodeRaw(file);
  const preview = await decodePreview(new Blob([file]), {
    maxEdge: 800, black: 0, white: 65535, gains: [1,1,1],
    matrix: [1,0,0,0,1,0,0,0,1], optics: false, cameraTone: false
  });
  assert.equal(preview.width, 687);
  assert.equal(preview.height, 459);
  assert.equal(preview.corrected, false);
  assert.equal(preview.toned, false);
  for (let y = 0; y < preview.height; y+=17) {
    for (let x = 0; x < preview.width; x+=19) {
      const i = (28+8*y)*raw.width+120+8*x;
      const j = 3*(y*preview.width+x);
      assert.equal(preview.data[j], raw.data[i]);
      assert.equal(preview.data[j+1], Math.round((raw.data[i+1]+raw.data[i+raw.width])/2));
      assert.equal(preview.data[j+2], raw.data[i+raw.width+1]);
    }
  }
  await assert.rejects(decodePreview(file, { maxEdge: 0 }));
});

test('EOS R profile, shading limits and camera tone', async () => {
  const image = await decodePreview(sample('eosr-iso-low.cr3'), { maxEdge: 500 });
  assert.equal(image.metadata.profile.length, 9);
  assert.ok(image.corrected && image.toned && image.width <= 500);
  const data = new Uint16Array(16).fill(10000);
  const raw = {...image.metadata, activeArea:[0,0,4,4], width:4, height:4, data,
    gains:[1,1,1], black:0, white:65535, matrix:[1,0,0,0,1,0,0,0,1]};
  const neutral = developRaw(raw, {cameraTone:false, shading:0});
  assert.ok(neutral.data.every(value => value === 10000));
  const toned = developRaw(raw, {optics:false});
  assert.ok(toned.data[0] > neutral.data[0]);
  assert.throws(() => developRaw(raw, {shading:2}));
});
