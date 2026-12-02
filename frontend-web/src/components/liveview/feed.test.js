import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { startFeed } from './feed';

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal('requestAnimationFrame', callback => setTimeout(callback, 1));
  vi.stubGlobal('cancelAnimationFrame', clearTimeout);
  vi.stubGlobal('URL', Object.assign(class {}, {
    createObjectURL: vi.fn(() => 'blob:frame'), revokeObjectURL: vi.fn(),
  }));
});
afterEach(() => { vi.useRealTimers(); vi.unstubAllGlobals(); });
const img = () => ({ src: '', decode: vi.fn(async () => {}), naturalWidth: 8, naturalHeight: 6, removeAttribute: vi.fn() });
const jpeg = () => new Response(new Blob(['test'],{ type:'image/jpeg' }), {
  headers: { 'X-Frame-Sequence':'one', 'Content-Type':'image/jpeg' },
});
it('counts and decodes each distinct sequence once and releases the displayed blob', async () => {
  const image = img(), read = vi.fn(async () => jpeg()), detach = vi.fn(), update = vi.fn();
  const stop = startFeed({ image, read, detach, update });
  await vi.advanceTimersByTimeAsync(500);
  expect(read.mock.calls.length).toBeGreaterThan(1);
  expect(image.decode).toHaveBeenCalledTimes(1);
  expect(update).toHaveBeenCalledWith(expect.objectContaining({state:'live', width:8, height:6}));
  stop();
  expect(detach).toHaveBeenCalledOnce();
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:frame');
});
it('aborts in-flight reads and never presents a late image', async () => {
  let complete;
  const read = vi.fn(() => new Promise(resolve => { complete = resolve; }));
  const image = img(), detach = vi.fn();
  const stop = startFeed({ image, read, detach, update:vi.fn() });
  stop();
  expect(read.mock.calls[0][1].aborted).toBe(true);
  complete(jpeg());
  await vi.advanceTimersByTimeAsync(300);
  expect(URL.createObjectURL).not.toHaveBeenCalled();
});
it('stops all traffic after a denied session', async () => {
  const read = vi.fn(async () => new Response(null,{status:403})), update=vi.fn(), detach=vi.fn();
  const stop=startFeed({ image:img(), read, detach, update });
  await vi.advanceTimersByTimeAsync(6000);
  expect(read).toHaveBeenCalledOnce();
  expect(update).toHaveBeenCalledWith(expect.objectContaining({state:'auth'}));
  stop();
  expect(detach).not.toHaveBeenCalled();
});
