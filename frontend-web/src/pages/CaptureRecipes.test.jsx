import { render, screen, fireEvent, waitFor, act, cleanup } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import CaptureRecipes from './CaptureRecipes';
import * as api from '../api/captureRecipeApi';

vi.mock('../api/cameraApi', () => ({ getAllCameras: vi.fn().mockResolvedValue([
  { id: 'cam', name: 'Test camera' }, { id: 'other', name: 'Other camera' },
]) }));
vi.mock('../api/captureRecipeApi', () => ({
  getCaptureRecipes: vi.fn(), saveCaptureRecipe: vi.fn(), deleteCaptureRecipe: vi.fn(),
  startCaptureRecipe: vi.fn(), getRecipeRuns: vi.fn(), getRecipeRun: vi.fn(),
  cancelRecipeRun: vi.fn(), getRecipeCapabilities: vi.fn(), downloadRecipeOriginal: vi.fn(),
}));

describe('Capture recipes', () => {
  afterEach(cleanup);
  beforeEach(() => {
    vi.clearAllMocks();
    api.getCaptureRecipes.mockResolvedValue([]);
    api.getRecipeRuns.mockResolvedValue([]);
    api.getRecipeCapabilities.mockResolvedValue({ focus: true, exposure: null, exposureStatus: 'UNSUPPORTED' });
    api.saveCaptureRecipe.mockImplementation(async (recipe) => ({ id: 'saved', recipe }));
  });

  it('saves real numeric sequence values without firing the shutter', async () => {
    render(<MemoryRouter><CaptureRecipes /></MemoryRouter>);
    await screen.findByText('Test camera');
    fireEvent.change(screen.getByLabelText('Recipe name'), { target: { value: 'Tabletop' } });
    fireEvent.change(screen.getByLabelText('Repeats'), { target: { value: '4' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save recipe' }));
    await waitFor(() => expect(api.saveCaptureRecipe).toHaveBeenCalledWith(expect.objectContaining({
      name: 'Tabletop', repeats: 4, intervalMillis: 1000,
      steps: [{ evOffset: 0, focusStep: 0, settleMillis: 0 }],
    })));
    expect(api.startCaptureRecipe).not.toHaveBeenCalled();
  });

  it('restores history and distinguishes originals from developed outputs', async () => {
    api.getRecipeRuns.mockResolvedValue([{ id: 'run', recipe: { name: 'Saved run', steps: [{}], repeats: 1 },
      completedFrames: 1, status: 'COMPLETED', startedAt: '2026-12-01T12:00:00Z' }]);
    api.getRecipeRun.mockResolvedValue({ id: 'run', recipe: { name: 'Saved run' }, status: 'COMPLETED',
      frames: [{ id: 'frame', index: 0, fileName: 'IMG.CR3', bytes: 100, sha256: 'abc', evOffset: 0 }] });
    render(<MemoryRouter><CaptureRecipes /></MemoryRouter>);
    fireEvent.click(await screen.findByRole('button', { name: 'Open Saved run' }));
    expect(await screen.findByRole('button', { name: 'Download original IMG.CR3' })).toBeInTheDocument();
    expect(screen.getByText(/Original bytes/)).toBeInTheDocument();
  });

  it('offers round-trippable supported exposure offsets', async () => {
    api.getRecipeCapabilities.mockResolvedValue({ focus: true, exposureStatus: 'AVAILABLE',
      exposure: { currentEv: 0, supportedEv: [0, 1 / 3] } });
    render(<MemoryRouter initialEntries={['/?camera=cam']}><CaptureRecipes /></MemoryRouter>);
    await screen.findByText('Test camera');
    fireEvent.click(screen.getByRole('button', { name: 'Check camera capabilities' }));
    expect(await screen.findByRole('status')).toHaveTextContent(String(1 / 3));
    const suggestion = document.querySelector('#supported-exposure-offsets option:last-child');
    expect(suggestion.value).toBe(String(1 / 3));
    fireEvent.change(screen.getByLabelText('EV offset 1'), { target: { value: suggestion.value } });
    fireEvent.click(screen.getByRole('button', { name: 'Save recipe' }));
    await waitFor(() => expect(api.saveCaptureRecipe).toHaveBeenCalledWith(expect.objectContaining({
      steps: [{ evOffset: 1 / 3, focusStep: 0, settleMillis: 0 }],
    })));
  });

  it('does not show a previous camera’s late capability response', async () => {
    const pending = Promise.withResolvers();
    api.getRecipeCapabilities.mockReturnValue(pending.promise);
    render(<MemoryRouter initialEntries={['/?camera=cam']}><CaptureRecipes /></MemoryRouter>);
    await screen.findByText('Other camera');
    fireEvent.click(screen.getByRole('button', { name: 'Check camera capabilities' }));
    fireEvent.change(screen.getByLabelText('Camera'), { target: { value: 'other' } });
    await act(async () => pending.resolve({ focus: true, exposureStatus: 'AVAILABLE',
      exposure: { currentEv: 1, supportedEv: [0, 1] } }));
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
  });
});
