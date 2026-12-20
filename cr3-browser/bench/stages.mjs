// Alternate process order in run.sh. A fresh process measures one file and
// one implementation, including its import-free Wasm initialization.
import { readFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

const [, , directory, file] = process.argv;
const module = name => import(pathToFileURL(resolve(directory, name)));
const { decodeRaw, developRaw } = await module('index.js');
const { correct, tone } = await module('optics.js');
const start = performance.now();
const buffer = readFileSync(file);
const raw = await decodeRaw(buffer.byteOffset === 0 && buffer.byteLength === buffer.buffer.byteLength
  ? buffer.buffer : buffer.buffer.slice(buffer.byteOffset, buffer.byteOffset + buffer.length));
const sensor = performance.now();
if (!raw.profile || !raw.toneSupported) throw Error('Expected supported camera and lens');
const rgb = developRaw(raw, { optics: false, cameraTone: false });
const developed = performance.now();
correct(rgb.data, rgb.width, rgb.height, raw.profile, 1);
const corrected = performance.now();
tone(rgb.data);
const finish = performance.now();
const peak = process.resourceUsage().maxRSS / 1024;
console.log(directory, file.split('/').pop(),
  ...[sensor-start, developed-sensor, corrected-developed, finish-corrected, finish-start, peak]
    .map(x => x.toFixed(1)), createHash('sha256').update(rgb.data).digest('hex'));
