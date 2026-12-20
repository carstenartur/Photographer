import {sample, linear, lossless} from './dng-fixtures.mjs';
import {writeFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import assert from 'node:assert/strict';
import {decodeDNGRaw} from '../target/npm/index.js';

export async function compareDng(cp) {
  const fixtures = [linear()];
  for (const bits of [10,12,14,16]) for (const le of [true,false]) fixtures.push(sample(bits,le));
  for (let mode=1;mode<=7;mode++) fixtures.push(sample(12,true,7,lossless(mode)));
  // Category 1 and signed differences +1, -1, +1, +1 distinguish the predictors.
  for (let mode=1;mode<=7;mode++) {
    const data = lossless(mode);
    data[36] = 1;
    data[data.length - 3] = 0b01000101;
    fixtures.push(sample(12,true,7,data));
  }
  const tile = sample(14);
  const v = new DataView(tile);
  v.setUint16(130+5*12,324,true);
  v.setUint16(130+6*12,325,true);
  v.setUint16(128,11,true);
  for (const [i,tag] of [[9,322],[10,323]]) {
    const p = 130+i*12;
    v.setUint16(p,tag,true);
    v.setUint16(p+2,4,true);
    v.setUint32(p+4,1,true);
    v.setUint32(p+8,2,true);
  }
  fixtures.push(tile);
  const paths = fixtures.map((data,i) => {
    const path = 'target/parity-'+i+'.dng';
    writeFileSync(path,new Uint8Array(data));
    return path;
  });
  const result = execFileSync('java',['-cp',cp,'test/DngReference.java',...paths],{encoding:'utf8'});
  const rows = result.split(/\r?\n/).filter(s=>s.startsWith('DNG '));
  assert.equal(rows.length, fixtures.length);
  for (const [i,file] of fixtures.entries()) {
    assert.deepEqual(JSON.parse(rows[i].slice(4)), [...(await decodeDNGRaw(file)).data], paths[i]);
  }
  console.log('DNG parity OK', rows.length);
}
