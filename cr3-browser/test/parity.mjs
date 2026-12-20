import {execFileSync} from 'node:child_process';
import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';

const samples = '../canon-cr3-imageio/src/test/resources/samples/';
const inputs = readFileSync('test/hashes.txt','utf8').trim().split(/\r?\n/).map(line => {
  const name = line.split(' ')[0];
  return samples + (name.startsWith('g5xm2-') ? 'research/' : '') + name;
});
const cp = readFileSync('target/jvm-classpath', 'utf8').trim();
const rows = execFileSync('java', ['-Xmx768m','-cp',cp,'test/Reference.java', ...inputs],
  {encoding:'utf8'}).split(/\r?\n/).filter(line => line.startsWith('REFERENCE\t'));
assert.equal(rows.length, inputs.length);
// A fresh Wasm instance per file also bounds peak memory on small runners.
for (const [i, row] of rows.entries()) {
  execFileSync(process.execPath, ['test/check-cr3.mjs', inputs[i], row], {stdio:'inherit'});
}

import {compareDng} from './dng-parity.mjs';
await compareDng(cp);
