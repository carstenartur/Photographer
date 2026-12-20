import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import assert from 'node:assert/strict';
import {readMetadata, extractPreview, decodeRaw} from '../target/npm/index.js';

const sha = data => createHash('sha256').update(data).digest('hex');
const [, , path, row] = process.argv;
const [, name, sensor, jpeg, w, h, iso, orientation, camera] = row.split('\t');
const file = new Blob([readFileSync(path)]);
const m = await readMetadata(file);
assert.deepEqual([m.width,m.height,m.iso,m.orientation,m.cameraModel],
  [+w,+h,+iso,+orientation,camera], name);
assert.equal(sha(await extractPreview(file)), jpeg, name + ' JPEG');
assert.equal(sha((await decodeRaw(file)).data), sensor, name + ' Bayer');
assert.equal(sha((await decodeRaw(file,{workers:4})).data), sensor, name + ' parallel Bayer');
console.log('JVM/Wasm OK', name);
