import { expect, it } from 'vitest';
import { runCameraInventoryRequest, runCameraRequest } from './cameraRequests';

it('lets separate cameras finish before diagnostics and holds later camera work until they finish', async () => {
  const first = Promise.withResolvers();
  const second = Promise.withResolvers();
  const diagnostics = Promise.withResolvers();
  const calls = [];
  const left = runCameraRequest('first', () => { calls.push('first'); return first.promise; });
  const right = runCameraRequest('second', () => { calls.push('second'); return second.promise; });
  const inventory = runCameraInventoryRequest(() => {
    calls.push('diagnostics');
    return diagnostics.promise;
  });
  const mutation = runCameraRequest('first', () => { calls.push('delete'); });
  try {
    await Promise.resolve();
    await Promise.resolve();
    expect(calls).toEqual(['first', 'second']);
    first.resolve();
    await left;
    expect(calls).toEqual(['first', 'second']);
    second.resolve();
    await right;
    await Promise.resolve();
    expect(calls).toEqual(['first', 'second', 'diagnostics']);
    diagnostics.resolve();
    await inventory;
    await mutation;
    expect(calls).toEqual(['first', 'second', 'diagnostics', 'delete']);
  } finally {
    first.resolve();
    second.resolve();
    diagnostics.resolve();
    await Promise.allSettled([left, right, inventory, mutation]);
  }
});

it('releases the queue after camera and diagnostics failures', async () => {
  await expect(runCameraRequest('failed', () => { throw new Error('camera offline'); }))
    .rejects.toThrow('camera offline');
  await expect(runCameraInventoryRequest(() => 'available')).resolves.toBe('available');
  await expect(runCameraInventoryRequest(() => { throw new Error('diagnostics offline'); }))
    .rejects.toThrow('diagnostics offline');
  await expect(runCameraRequest('failed', () => 'deleted')).resolves.toBe('deleted');
});
