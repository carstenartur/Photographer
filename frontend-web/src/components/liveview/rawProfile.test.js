import { expect, it } from 'vitest';
import { parseProfile, rawZebra } from './rawProfile';

const curve = Array.from({length:256},(_,i) => (i/255)**2);
const profile = {schema:'photographer.live/1',cameraId:'cam',model:'G5',iso:125,aperture:4,
  errors:[.01,.02,.03],curves:[curve,curve,curve]};

it('uses the maximum calibrated channel and hides low signals', () => {
  const data = new Uint8ClampedArray([0,243,0,255,240,240,240,255]);
  const p = parseProfile(JSON.stringify(profile),'cam');
  expect(rawZebra({width:2,data},p.curves,.9)).toBe(.5);
  expect(data[3]).toBe(230);
  expect(data[7]).toBe(0);
});

it('refuses another profile, an invalid error and an inverted curve', () => {
  expect(() => parseProfile(JSON.stringify(profile),'other')).toThrow();
  expect(() => parseProfile(JSON.stringify({...profile,errors:[0,.081,0]}),'cam')).toThrow();
  expect(() => parseProfile(JSON.stringify({...profile,curves:[curve,curve,curve.toReversed()]}),'cam')).toThrow();
});

it('estimates conservative ETTR steps and does not infer a clipped peak', async () => {
  const {ettr} = await import('./rawProfile');
  expect(ettr([128,128,128,255],profile,.90)).toContain('+1.67 EV');
  expect(ettr([255,0,0,255],profile,.90)).toContain('recheck');
  expect(ettr([0,0,0,255],profile,.90)).toContain('too low');
});
