import { cleanup, render, screen, fireEvent } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { authenticatedFetch } from '../api/auth';
import StackGallery from './StackGallery';

vi.mock('../api/jobApi', () => ({ getAllJobs: vi.fn().mockResolvedValue([
  { id: 'one/two', status: 'COMPLETED', frames: ['first', 'second'] },
]) }));
vi.mock('../api/auth', () => ({ authenticatedFetch: vi.fn(), apiUrl: (path) => path }));
vi.mock('../components/RawFrameBrowser', () => ({ default: () => null }));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

it('keeps classic as the default and discards stale images when changing fusion', async () => {
  const revoke = vi.fn();
  vi.stubGlobal('URL', { createObjectURL: () => 'blob:stack', revokeObjectURL: revoke });
  authenticatedFetch.mockResolvedValueOnce(new Response('classic'))
    .mockResolvedValueOnce(new Response('regional', {
      headers: { 'X-Photographer-Stack-Fusion': 'REGIONAL', 'X-Photographer-Stack-Source': 'RAW' },
    }));
  render(<StackGallery />);
  const mode = await screen.findByLabelText('Focus fusion');
  const merge = screen.getByRole('button', { name: 'Merge Stack' });
  expect(mode).toHaveValue('PIXEL');
  fireEvent.click(merge);
  expect(mode).toBeDisabled();
  await screen.findByText('Download Merged PNG');
  expect(authenticatedFetch).toHaveBeenCalledWith('/analysis/merge-stored-stack/one%2Ftwo', { method: 'POST' });
  fireEvent.change(mode, { target: { value: 'REGIONAL' } });
  expect(revoke).toHaveBeenCalledWith('blob:stack');
  expect(screen.queryByText('Download Merged PNG')).not.toBeInTheDocument();
  fireEvent.click(merge);
  await screen.findByText('Developed from camera RAW.');
  expect(authenticatedFetch).toHaveBeenCalledWith('/analysis/merge-stored-stack/one%2Ftwo?fusion=REGIONAL',
    { method: 'POST' });
});

it('rejects a classic result from an older service that ignores fusion', async () => {
  authenticatedFetch.mockResolvedValueOnce(new Response('classic'));
  render(<StackGallery />);
  fireEvent.change(await screen.findByLabelText('Focus fusion'), { target: { value: 'REGIONAL' } });
  fireEvent.click(screen.getByText('Merge Stack'));
  expect(await screen.findByText(/did not confirm regional fusion/)).toBeInTheDocument();
  expect(screen.queryByText('Download Merged PNG')).not.toBeInTheDocument();
});
