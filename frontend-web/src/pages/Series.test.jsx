import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { requestBlob } from '../api/auth';
import Series from './Series';

vi.mock('../api/auth', () => ({ requestBlob: vi.fn() }));
vi.mock('../api/jobApi', () => ({ getAllJobs: async () => [
  { id: 'sweep', status: 'COMPLETED', frames: ['a', 'b', 'c'] },
] }));
afterEach(() => { cleanup(); vi.clearAllMocks(); });

it('sends a one-based plane and discards stale renders', async () => {
  URL.createObjectURL = vi.fn(() => 'blob:series');
  URL.revokeObjectURL = vi.fn();
  requestBlob.mockResolvedValue(new Blob(['png']));
  render(<Series />);
  await screen.findByText(/sweep/);
  fireEvent.change(screen.getByLabelText(/Source/), { target: { value: 'sweep' } });
  fireEvent.change(screen.getByLabelText(/Operation/), { target: { value: 'REFOCUS' } });
  fireEvent.change(screen.getByRole('slider'), { target: { value: '2' } });
  fireEvent.click(screen.getByText('Process series'));
  await screen.findByText('Download PNG');
  const [path, { body }] = requestBlob.mock.calls[0];
  expect(path).toBe('/analysis/series');
  expect(Object.fromEntries(body)).toEqual({ jobId: 'sweep', mode: 'REFOCUS', plane: '2' });
  fireEvent.change(screen.getByRole('slider'), { target: { value: '3' } });
  expect(screen.queryByText('Download PNG')).toBeNull();
});

it('requires a matching sweep and offers the calibrated map as a download', async () => {
  URL.createObjectURL = vi.fn(() => 'blob:metric');
  URL.revokeObjectURL = vi.fn();
  requestBlob.mockResolvedValue(new Blob(['map']));
  render(<Series />);
  await screen.findByText(/sweep/);
  fireEvent.change(screen.getByLabelText(/Source/), { target: { value: 'sweep' } });
  fireEvent.change(screen.getByLabelText(/Operation/), { target: { value: 'METRIC' } });
  const input = screen.getByLabelText(/Calibration JSON/);
  const profile = {captureProfile:'other', planeError:0.2,
    calibration:{profile:'lens', metres:[1, 2, 3], errorMetres:0.01}};
  fireEvent.change(input, {target:{value:JSON.stringify(profile)}});
  fireEvent.click(screen.getByText('Process series'));
  await screen.findByRole('alert');
  expect(requestBlob).not.toHaveBeenCalled();
  profile.captureProfile = 'lens';
  fireEvent.change(input, {target:{value:JSON.stringify(profile)}});
  fireEvent.click(screen.getByText('Process series'));
  await screen.findByText(/Download metric map/);
  const body = requestBlob.mock.calls[0][1].body;
  expect(body.get('mode')).toBe('DEPTH');
  expect(body.get('metric').type).toBe('application/json');
  expect(screen.queryByRole('img')).toBeNull();
});
