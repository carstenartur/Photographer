import { cleanup, render, screen, fireEvent } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { authenticatedFetch, requestBlob } from '../api/auth';
import StackGallery from './StackGallery';

vi.mock('../api/jobApi', () => ({ getAllJobs: vi.fn().mockResolvedValue([
  { id: 'one/two', status: 'COMPLETED', frames: ['first', 'second'] },
]) }));
vi.mock('../api/auth', () => ({ authenticatedFetch: vi.fn(), requestBlob: vi.fn() }));
vi.mock('../components/RawFrameBrowser', () => ({ default: () => null }));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

it('keeps classic as the default and discards stale images when changing fusion', async () => {
  const revoke = vi.fn();
  vi.stubGlobal('URL', { createObjectURL: (blob) => blob.type === 'image/jpeg' ? 'blob:first' : 'blob:stack',
    revokeObjectURL: revoke });
  requestBlob.mockResolvedValueOnce(new Blob(['first'], { type: 'image/jpeg' }))
    .mockRejectedValueOnce(new Error('Missing frame'));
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
  expect(await screen.findByAltText('First captured frame')).toHaveAttribute('src', 'blob:first');
  expect(requestBlob).toHaveBeenCalledWith('/jobs/one%2Ftwo/frames/first/image',
    { signal: expect.any(AbortSignal) });
  expect(authenticatedFetch).toHaveBeenCalledWith('/analysis/merge-stored-stack/one%2Ftwo', { method: 'POST' });
  fireEvent.change(mode, { target: { value: 'REGIONAL' } });
  expect(revoke).toHaveBeenCalledWith('blob:stack');
  expect(revoke).toHaveBeenCalledWith('blob:first');
  expect(screen.queryByText('Download Merged PNG')).not.toBeInTheDocument();
  fireEvent.click(merge);
  await screen.findByText('Developed from camera RAW.');
  expect(await screen.findByText('No image data')).toBeInTheDocument();
  expect(screen.getByText('Download Merged PNG')).toBeInTheDocument();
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

it('requests adaptive alignment and rejects a different fusion response', async () => {
  authenticatedFetch.mockResolvedValueOnce(new Response('wrong method', {
    headers: { 'X-Photographer-Stack-Fusion': 'REGIONAL' },
  }));
  render(<StackGallery />);
  fireEvent.change(await screen.findByLabelText('Focus fusion'), { target: { value: 'ADAPTIVE' } });
  expect(screen.getByText(/focus breathing/)).toBeInTheDocument();
  fireEvent.click(screen.getByText('Merge Stack'));
  expect(await screen.findByText(/did not confirm adaptive fusion/)).toBeInTheDocument();
  expect(authenticatedFetch).toHaveBeenCalledWith('/analysis/merge-stored-stack/one%2Ftwo?fusion=ADAPTIVE',
    { method: 'POST' });
  expect(screen.queryByText('Download Merged PNG')).not.toBeInTheDocument();
});

it.each([null, '0', '1'])('shows local adjustments (%s) within the adjusted frame count', async (local) => {
  vi.stubGlobal('URL', { createObjectURL: () => 'blob:stack', revokeObjectURL: vi.fn() });
  requestBlob.mockRejectedValueOnce(new Error('Missing frame'));
  authenticatedFetch.mockResolvedValueOnce(new Response('aligned', {
    headers: {
      'X-Photographer-Stack-Fusion': 'ADAPTIVE', 'X-Photographer-Stack-Frame-Count': '2',
      'X-Photographer-Stack-Adjusted': '1',
      ...(local != null && { 'X-Photographer-Stack-Local': local }),
    },
  }));
  render(<StackGallery />);
  fireEvent.change(await screen.findByLabelText('Focus fusion'), { target: { value: 'ADAPTIVE' } });
  fireEvent.click(screen.getByText('Merge Stack'));
  const count = await screen.findByText(/Alignment changed 1 of 1 frames/);
  expect(count.textContent.includes('Local corrections only in 1')).toBe(local === '1');
});
it('sends marked tiles in row order and reports original positions when the merge uses one frame', async () => {
  vi.stubGlobal('URL', { createObjectURL: () => 'blob:focus', revokeObjectURL: vi.fn() });
  requestBlob.mockResolvedValue(new Blob(['first'], { type: 'image/jpeg' }));
  authenticatedFetch.mockResolvedValueOnce(new Response('selected', {
    headers: {
      'X-Photographer-Stack-Fusion': 'ADAPTIVE_FIXED',
      'X-Photographer-Stack-Frame-Count': '1',
      'X-Photographer-Stack-Selection': 'REDUCED',
      'X-Photographer-Stack-Indices': '1',
    },
  }));
  render(<StackGallery />);
  fireEvent.change(await screen.findByLabelText('Focus fusion'), { target: { value: 'ADAPTIVE_FIXED' } });
  fireEvent.click(screen.getByText('Choose focus areas'));
  const merge = screen.getByText('Merge using marked areas');
  expect(merge).toBeDisabled();
  const preview = await screen.findByAltText('First frame for focus areas');
  Object.defineProperties(preview, { naturalWidth: { value: 640 }, naturalHeight: { value: 896 } });
  fireEvent.load(preview);
  const last = screen.getByLabelText('Row 14, column 10');
  fireEvent.keyDown(last, { key: 'ArrowUp' });
  expect(screen.getByLabelText('Row 13, column 10')).toHaveFocus();
  fireEvent.click(last);
  fireEvent.click(screen.getByLabelText('Row 1, column 2'));
  expect(screen.getByLabelText('Row 1, column 2')).toHaveAttribute('aria-pressed', 'true');
  fireEvent.click(merge);
  expect(await screen.findByText('SML selected frame 2.')).toBeInTheDocument();
  expect(authenticatedFetch).toHaveBeenCalledWith(
    '/analysis/merge-stored-stack/one%2Ftwo?fusion=ADAPTIVE_FIXED&sml=10%2C14%2C1%2C139', { method: 'POST' });
  fireEvent.click(screen.getByText('Clear areas'));
  expect(merge).toBeDisabled();
  fireEvent.click(screen.getByText('Close areas'));
  expect(screen.queryByLabelText('Focus areas')).not.toBeInTheDocument();
});

it('does not present a full merge from an old service as a successful selection', async () => {
  vi.stubGlobal('URL', { createObjectURL: () => 'blob:focus', revokeObjectURL: vi.fn() });
  requestBlob.mockResolvedValue(new Blob(['first'], { type: 'image/jpeg' }));
  authenticatedFetch.mockResolvedValueOnce(new Response('full', {
    headers: { 'X-Photographer-Stack-Fusion': 'ADAPTIVE_AUTO' },
  }));
  render(<StackGallery />);
  fireEvent.change(await screen.findByLabelText('Focus fusion'), { target: { value: 'ADAPTIVE_AUTO' } });
  fireEvent.click(screen.getByText('Choose focus areas'));
  const preview = await screen.findByAltText('First frame for focus areas');
  Object.defineProperties(preview, { naturalWidth: { value: 640 }, naturalHeight: { value: 896 } });
  fireEvent.load(preview);
  fireEvent.click(screen.getByLabelText('Row 3, column 2'));
  fireEvent.click(screen.getByText('Merge using marked areas'));
  expect(await screen.findByText(/did not confirm the requested focus areas/)).toBeInTheDocument();
  expect(screen.queryByText('Download Merged PNG')).not.toBeInTheDocument();
});

it('sends the four quadrants per marked area and respects the selection limit', async () => {
  vi.stubGlobal('URL', { createObjectURL: () => 'blob:focus', revokeObjectURL: vi.fn() });
  requestBlob.mockResolvedValue(new Blob(['first'], { type: 'image/jpeg' }));
  authenticatedFetch.mockResolvedValueOnce(new Response('fallback', {
    headers: {
      'X-Photographer-Stack-Selection': 'UNRESOLVED',
      'X-Photographer-Stack-Indices': '0,1',
      'X-Photographer-Stack-Frame-Count': '2',
    },
  }));
  render(<StackGallery />);
  fireEvent.click(await screen.findByText('Choose focus areas'));
  const preview = await screen.findByAltText('First frame for focus areas');
  Object.defineProperties(preview, { naturalWidth: { value: 552 }, naturalHeight: { value: 309 } });
  fireEvent.load(preview);
  const split = screen.getByLabelText(/Check four parts/);
  fireEvent.click(split);
  for (let i = 1; i <= 9; i++) fireEvent.click(screen.getByLabelText(`Row 1, column ${i}`));
  expect(screen.getByLabelText('Row 1, column 9')).toHaveAttribute('aria-pressed', 'false');
  fireEvent.click(screen.getByText('Clear areas'));
  fireEvent.click(screen.getByLabelText('Row 10, column 18'));
  fireEvent.click(screen.getByLabelText('Row 1, column 1'));
  fireEvent.click(screen.getByText('Merge using marked areas'));
  expect(await screen.findByText('Unclear focus peaks. Used all frames.')).toBeInTheDocument();
  expect(decodeURIComponent(authenticatedFetch.mock.calls[0][0])).toBe(
    '/analysis/merge-stored-stack/one/two?sml=36,20,0,1,36,37,682,683,718,719');
});
