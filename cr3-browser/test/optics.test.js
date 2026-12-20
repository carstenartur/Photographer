import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { correct } from '../optics.js';

test('mirrored row cache preserves the alpha.2 remap across edges and center lines', () => {
  const digest = createHash('sha256');
  const profiles = [
    [0,0,0,1,1,0,0,0,1],
    [0.05244,-0.18697,0.04965,1.0004629,1.0002308,0.9661,-2.5696,0.546,0.9217609320846545],
    [0.024775,-0.084337,0.064191,1.0002511,1.0000958,-0.5656727272727273,
      -0.6029975935828876,0.3795954545454545,0.9997411603108048]
  ];
  for (const [w,h] of [[2,2],[5,7],[14,13],[25,32],[44,36],[687,459],[1124,750]]) {
    for (const profile of profiles) {
      const data = new Uint16Array(w*h*3);
      for (let i=0; i<data.length; ++i) data[i] = (i*73+321*(i%3))%65536;
      correct(data, w, h, profile, 1);
      digest.update(data);
    }
  }
  // SHA-256 over concatenated little-endian uint16 images from the scalar alpha.2 renderer.
  assert.equal(digest.digest('hex'), 'ae949e57a77b468d1ae3db08240da16dabbea6eee5a8834660fe7f72e8819c86');
});
