import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import * as api from '../api/originalImport';
import OriginalImport from './OriginalImport';

vi.mock('../api/originalImport', () => ({
  history: vi.fn(), browse: vi.fn(), start: vi.fn(), change: vi.fn(), media: vi.fn(),
}));
afterEach(() => { cleanup(); vi.clearAllMocks(); });

it('keeps verified originals available during backup failure and retries backup separately', async () => {
  api.history.mockResolvedValue([{ id: 'job', camera: 'p', name: 'IMG.CR3', state: 'VERIFIED', backup: 'FAILED', bytes: 42, attempts: 1 }]);
  api.change.mockResolvedValue({});
  render(<MemoryRouter><OriginalImport cameraId="p" /></MemoryRouter>);
  expect(await screen.findByRole('button', { name: /download original/i })).toBeVisible();
  expect(screen.getByRole('button', { name: /embedded JPEG preview/i })).toBeVisible();
  fireEvent.click(screen.getByRole('button', { name: /retry backup/i }));
  await waitFor(() => expect(api.change).toHaveBeenCalledWith('job', 'backup-retry', expect.anything()));
});

it('discards a late card response after switching cameras', async () => {
  api.history.mockResolvedValue([]);
  const listing = Promise.withResolvers();
  api.browse.mockReturnValue(listing.promise);
  const view = render(<MemoryRouter><OriginalImport cameraId="first" /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: /browse card/i }));
  const signal = api.browse.mock.calls[0][1];
  view.rerender(<MemoryRouter><OriginalImport cameraId="second" /></MemoryRouter>);
  expect(signal.aborted).toBe(true);
  listing.resolve({ items: [{ id: 'old', name: 'first.CR3' }], truncated: false });
  await waitFor(() => expect(api.history).toHaveBeenCalledTimes(2));
  expect(screen.queryByText('first.CR3')).toBeNull();
});

it('imports only a server-issued selection and identifies a truncated catalog', async () => {
  api.history.mockResolvedValue([]);
  api.browse.mockResolvedValue({ items: [{ id: 'token', name: 'IMG.CR3', folder: '100CANON', card: 'sd' }], truncated: true });
  api.start.mockResolvedValue({});
  render(<MemoryRouter><OriginalImport cameraId="p" /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: /browse card/i }));
  fireEvent.click(await screen.findByRole('button', { name: 'Import IMG.CR3' }));
  expect(api.start).toHaveBeenCalledWith('p', 'token', expect.anything());
  expect(screen.getByText(/scan limit/i)).toBeVisible();
});

it('requests the next camera page using the opaque continuation before selecting a later original', async () => {
  api.history.mockResolvedValue([]);
  api.browse.mockResolvedValueOnce({ items: [], nextCursor: 'opaque' })
    .mockResolvedValueOnce({ items: [{ id: 'later', card: 'sd', folder: '101', name: '257.CR3' }], nextCursor: null });
  api.start.mockResolvedValue({});
  render(<MemoryRouter><OriginalImport cameraId="p" /></MemoryRouter>);
  fireEvent.click(screen.getByRole('button', { name: /browse card/i }));
  fireEvent.click(await screen.findByRole('button', { name: /next camera page/i }));
  expect(api.browse).toHaveBeenLastCalledWith('p', expect.anything(), 'opaque');
  fireEvent.click(await screen.findByRole('button', { name: 'Import 257.CR3' }));
  expect(api.start).toHaveBeenCalledWith('p', 'later', expect.anything());
});
