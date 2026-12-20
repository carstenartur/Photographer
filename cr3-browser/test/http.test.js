import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {openCR3} from '../http.js';

const url = 'https://example.org/file.cr3';
const sample = name => readFileSync('../canon-cr3-imageio/src/test/resources/samples/' + name + '.cr3');
for (const name of ['sample','eosr-iso-low']) {
  test('non-overlapping progressive reads ' + name, async t => {
    const file = sample(name);
    let next = 0;
    t.mock.method(globalThis, 'fetch', async (_, {headers}) => {
      const [a,b] = headers.Range.match(/\d+/g).map(Number);
      assert.equal(a, next);
      next = b + 1;
      return new Response(file.subarray(a,next), {status:206, headers:{'Content-Range':'bytes '+a+'-'+b+'/'+file.length}});
    });
    const reader = openCR3(url);
    assert.ok((await reader.thumbnail()).size > 1000);
    assert.equal(reader.bytes,24576);
    const [a,b] = await Promise.all([reader.preview(),reader.preview()]);
    assert.equal(a.size,b.size);
    assert.ok(a.size > 100000 && reader.bytes < 300000);
    assert.deepEqual(Buffer.from(await (await reader.file()).arrayBuffer()),file);
    assert.equal(reader.bytes,file.length);
  });
}

test('ignoring Range requires opt-in or an explicit file request', async t => {
  const part = sample('sample').subarray(0,200000);
  t.mock.method(globalThis, 'fetch', async () => new Response(part));
  await assert.rejects(openCR3(url).thumbnail(), /ignores Range/);
  const reader = openCR3(url,{allowFull:true});
  assert.ok(await reader.preview());
  assert.equal((await reader.file()).size, reader.bytes);
});

test('reject invalid, truncated and oversized responses and cancellation', async t => {
  for (const range of ['bytes 1-24575/30000','bytes 0-24575/200000000','bytes 0-24575/30000']) {
    t.mock.method(globalThis,'fetch',async () => new Response('short',{status:206,headers:{'Content-Range':range}}));
    await assert.rejects(openCR3(url).preview(), /Content-Range|Truncated/);
  }
  assert.throws(() => openCR3('javascript:void(0)'));
  await assert.rejects(openCR3(url,{signal:AbortSignal.abort()}).file(), {name:'AbortError'});
});
