import { render, screen } from '@testing-library/react';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { expect, it, vi } from 'vitest';
import CameraDiagnostics from './CameraDiagnostics';

vi.mock('../api/cameraApi', () => ({ getCameraCapabilities: vi.fn().mockResolvedValue({
  model: 'Fixture camera', firmwareVersion: '1.2.3', catalogAvailable: true,
  capabilities: [{ id: 'still-capture', availability: 'METHOD_METADATA_UNKNOWN',
    requiredMethods: ['POST'], advertisedMethods: [], methodMetadataKnown: false }],
}) }));

it('keeps unknown camera methods distinct from working support', async () => {
  render(<MemoryRouter initialEntries={['/cameras/one/diagnostics']}><Routes>
    <Route path="/cameras/:id/diagnostics" element={<CameraDiagnostics />} />
  </Routes></MemoryRouter>);
  expect(await screen.findByText('Fixture camera')).toBeInTheDocument();
  expect(screen.getByText('Methods not reported by camera')).toBeInTheDocument();
  expect(screen.getByText(/firmware and connection testing remain separate/)).toBeInTheDocument();
});
