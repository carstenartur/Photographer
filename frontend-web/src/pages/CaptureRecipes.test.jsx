import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import CaptureRecipes from './CaptureRecipes';
import * as api from '../api/captureRecipeApi';

vi.mock('../api/cameraApi', () => ({ getAllCameras: vi.fn().mockResolvedValue([{ id: 'cam', name: 'Test camera' }]) }));
vi.mock('../api/captureRecipeApi', () => ({
  getCaptureRecipes: vi.fn(), saveCaptureRecipe: vi.fn(), deleteCaptureRecipe: vi.fn(),
  startCaptureRecipe: vi.fn(), getRecipeRuns: vi.fn(), getRecipeRun: vi.fn(),
  cancelRecipeRun: vi.fn(), getRecipeCapabilities: vi.fn(), downloadRecipeOriginal: vi.fn(),
}));

describe('Capture recipes', () => {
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
});
