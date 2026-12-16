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
