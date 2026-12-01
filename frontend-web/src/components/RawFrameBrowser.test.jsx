import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import RawFrameBrowser from './RawFrameBrowser';
import { rawFrameCatalog, rawFrameExport, rawFramePreview } from '../api/rawFrameApi';

vi.mock('../api/rawFrameApi', () => ({
  rawFrameSource: (job, frame) => `/${job}/${frame}`,
  rawFrameCatalog: vi.fn(), rawFramePreview: vi.fn(), rawFrameExport: vi.fn(),
}));

beforeEach(() => {
  sessionStorage.clear();
  rawFrameCatalog.mockResolvedValue({ primaryTrack: 2, calibratedFirstFrame: true,
    tracks: [{ index: 2, count: 11, width: 2, height: 2 }, { index: 4, count: 1, width: 2, height: 2 }] });
  rawFramePreview.mockImplementation((source, track, i, size) => Promise.resolve({ url: `${source}/${track}/${i}/${size}` }));
  rawFrameExport.mockResolvedValue({ url: 'download' });
  URL.createObjectURL = vi.fn(blob => `blob:${blob.url}`);
  URL.revokeObjectURL = vi.fn();
  vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {});
});
afterEach(() => { cleanup(); vi.clearAllMocks(); vi.restoreAllMocks(); });

it('changes actual indexed pixels, bounds the filmstrip, and restores a capture selection', async () => {
  const view = render(<RawFrameBrowser jobId="one" frameId="a" />);
  await screen.findByAltText('Preview of track 2, frame 1');
  expect(screen.queryByRole('button', { name: 'Frame 6' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Next frames' }));
  expect((await screen.findByAltText('Preview of track 2, frame 6')).getAttribute('src')).toBe('blob:/one/a/2/5/960');
  fireEvent.change(screen.getByLabelText('Export through frame'), { target: { value: '7' } });
  fireEvent.click(screen.getByRole('button', { name: 'Download range as ZIP' }));
  await waitFor(() => expect(rawFrameExport).toHaveBeenCalledWith('/one/a', 2, 5, 6, 'TIFF', expect.any(AbortSignal)));
  view.rerender(<RawFrameBrowser jobId="one" frameId="b" />);
  expect((await screen.findByAltText('Preview of track 2, frame 1')).getAttribute('src')).toBe('blob:/one/b/2/0/960');
  view.rerender(<RawFrameBrowser jobId="one" frameId="a" />);
  await screen.findByAltText('Preview of track 2, frame 6');
  fireEvent.change(screen.getByLabelText('Sensor track'), { target: { value: '4' } });
  await screen.findByAltText('Preview of track 4, frame 1');
  expect(screen.queryByRole('option', { name: /Calibrated sensor/ })).toBeNull();
  expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:/one/a/2/5/960');
});

it('browses an owner-resolved original source without a job frame', async () => {
  render(<RawFrameBrowser source="/imports/owned/raw-frames" />);
  expect((await screen.findByAltText('Preview of track 2, frame 1')).getAttribute('src'))
    .toBe('blob:/imports/owned/raw-frames/2/0/960');
});
