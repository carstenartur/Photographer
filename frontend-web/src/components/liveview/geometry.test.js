import { describe, expect, it } from 'vitest';
import { cropBox, fitFrame, deliveredRate, obsCameras } from './geometry';

describe('live view geometry and measurements', () => {
  it('centers a portrait crop on landscape pixels', () => {
    expect(cropBox(600,400,'1:1')).toEqual({ x: 100, y: 0, width: 400, height: 400 });
    expect(cropBox(400,600,'4:3')).toEqual({ x: 0, y: 150, width: 400, height: 300 });
  });
  it('fits landscape and portrait pixels into responsive stages', () => {
    expect(fitFrame(300,600,600,400)).toEqual({ width: 300, height: 200 });
    expect(fitFrame(900,300,400,600)).toEqual({ width: 200, height: 300 });
  });
  it('measures only recent presentations and reports stalling', () => {
    expect(deliveredRate([0,250,500],500)).toBe(4);
    expect(deliveredRate([0,250,500],4000)).toBe(0);
    expect(deliveredRate([500],500)).toBeNull();
  });
  it('accepts distinct explicit profiles and rejects overfull scenes', () => {
    expect(obsCameras('?camera=a&camera=b&camera=a')).toEqual(['a','b']);
    expect(obsCameras('?camera=a&camera=b&camera=c&camera=d&camera=e')).toEqual([]);
  });
});
