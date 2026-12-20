import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Routes, Route } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import CameraDiagnostics from './CameraDiagnostics';
afterEach(cleanup);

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

it('compares a local report without replacing the connected camera', async () => {
  render(<MemoryRouter initialEntries={['/cameras/one/diagnostics']}><Routes>
    <Route path="/cameras/:id/diagnostics" element={<CameraDiagnostics />} />
  </Routes></MemoryRouter>);
  const input = await screen.findByLabelText('Compare with saved report');
  const data = {schema:'photographer.camera/1',model:'Other',firmwareVersion:'1.0',
    mode:'Auto',catalogAvailable:true,capabilities:[]};
  fireEvent.change(input,{target:{files:[{size:100,text:async () => JSON.stringify(data)}]}});
  expect(await screen.findByText('Absent')).toBeInTheDocument();
  expect(screen.getByText(/Different model/)).toBeInTheDocument();
  fireEvent.change(input,{target:{files:[{size:3000000}]}});
  expect(await screen.findByRole('alert')).toBeInTheDocument();
  expect(screen.queryByText('Absent')).toBeNull();
});
