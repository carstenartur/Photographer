import { expect, it } from 'vitest';
import { analyse } from './scopes';

it('detects channel clipping even at low luma and counts dark pixels', () => {
  const frame = new Uint8ClampedArray([255,0,0,255,0,0,0,255]);
  const result = analyse(frame,2,'Zebra',245);
  expect(result.highlights).toBe(1);
  expect(result.shadows).toBe(1);
  expect(result.bins[0][255]).toBe(1);
  expect(result.bins[2][0]).toBe(2);
  expect(frame[3]).toBe(220);
  expect(frame[7]).toBe(0);
});

it('marks a sharp centre and leaves a flat field transparent', () => {
  const frame = new Uint8ClampedArray(36);
  analyse(frame,3,'Focus peaking',240);
  expect(frame[19]).toBe(0);
  frame.fill(255,16,19);
  analyse(frame,3,'Focus peaking',240);
  expect(frame[19]).toBe(240);
});

it('shows false colour at both boundaries', () => {
  const frame = new Uint8ClampedArray([5,5,5,255,245,245,245,255]);
  analyse(frame,2,'False colour',245);
  expect([...frame]).toEqual([80,40,220,215,255,40,40,215]);
});
