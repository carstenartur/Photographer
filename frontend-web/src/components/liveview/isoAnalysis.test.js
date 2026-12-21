import {expect,it} from 'vitest';
import {analyseIso} from './isoAnalysis';

const sample = (iso,n) => ({iso,metrics:{inputNoise:n && Array(4).fill(n)}});

it('requires a full stop and three valid points and detects an agreeing abrupt read noise drop', () => {
  const input = [sample(100,4),sample(160,4.1),sample(200,4.2),sample(400,2)];
  expect(analyseIso(input)).toEqual(['Possible gain switch · ISO 200 → 400','Near-invariant read noise · ISO 100–200']);
  input[1]=sample(160,null);
  input[3].metrics.inputNoise[0] = 4;
  expect(analyseIso(input)).toEqual([]);
});
