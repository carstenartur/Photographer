import test from 'node:test';
import assert from 'node:assert/strict';
import {comparison} from '../comparison.js';

test('same landmarks after switching JPEG, preview and full RGB', () => {
  function map(id,stage,x,y) {
    const [dx,dy,sx,sy]=comparison(id,stage).match(/[-+.\de]+(?=%|,|\))/g).map(Number);
    return [dx*12+x*sx,dy*8+y*sy];
  }
  for(const [id,x,y,u,v] of [[4696,900,600,873.5,580.1],[5634,900,600,879,589],
      [3506,600,400,600,399.4],[4654,600,400,600,399],[3496,600,400,599.5,399.5]]) {
    const [a,b]=map(id,'preview',u,v);
    for(const stage of ['raw','full']) {
      const [c,d]=map(id,stage,x,y);
      assert.ok(Math.hypot(a-c,b-d)<1.2,String(id));
    }
  }
  assert.equal(comparison(0,'raw'),'');
});
