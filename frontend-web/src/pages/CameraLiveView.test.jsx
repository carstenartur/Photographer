import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, expect, it, vi } from 'vitest';
import CameraLiveView from './CameraLiveView';

afterEach(cleanup);

vi.mock('../components/liveview/PreviewStage',() => ({default:({guides,enabled}) =>
  <output>{[guides.aspect,guides.grid,String(guides.portrait),guides.safe,enabled?'running':'idle'].join(' ')}</output>}));
it('saves and restores named guides per camera and stops its feed', () => {
  render(<MemoryRouter initialEntries={['/cameras/left/live-view']}><Routes>
    <Route path="/cameras/:id/live-view" element={<CameraLiveView/>}/>
  </Routes></MemoryRouter>);
  fireEvent.change(screen.getByLabelText('Crop aspect'),{target:{value:'4:5'}});
  fireEvent.click(screen.getByLabelText('Portrait eye line'));
  fireEvent.change(screen.getByLabelText('Preset name'),{target:{value:'Headshot'}});
  fireEvent.click(screen.getByRole('button',{name:'Save preset'}));
  fireEvent.click(screen.getByRole('button',{name:'Reset guides'}));
  fireEvent.change(screen.getByLabelText('Saved presets'),{target:{value:'Headshot'}});
  expect(screen.getByText('4:5 None true 0 running')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button',{name:'Stop preview'}));
  expect(screen.getByText('4:5 None true 0 idle')).toBeInTheDocument();
  expect(screen.getByRole('link',{name:'Open OBS source'})).toHaveAttribute('href','/obs?camera=left');
});

it('releases reference URLs on replacement, invalid decode and removal', async () => {
  const create = vi.fn().mockReturnValueOnce('blob:first').mockReturnValueOnce('blob:bad').mockReturnValueOnce('blob:last');
  const revoke = vi.fn();
  const originalCreate = URL.createObjectURL, originalRevoke = URL.revokeObjectURL;
  URL.createObjectURL = create;
  URL.revokeObjectURL = revoke;
  const decode = vi.fn().mockResolvedValueOnce().mockRejectedValueOnce(new Error()).mockResolvedValueOnce();
  vi.stubGlobal('Image', class { decode() { return decode(); } });
  try {
    const view = render(<MemoryRouter initialEntries={['/cameras/left/live-view']}><Routes>
      <Route path="/cameras/:id/live-view" element={<CameraLiveView/>}/>
    </Routes></MemoryRouter>);
    const pick = () => fireEvent.change(screen.getByLabelText('Local reference'),{
      target:{files:[new File(['test'],'test.png',{type:'image/png'})]},
    });
    pick();
    expect(await screen.findByRole('button',{name:'Remove reference'})).toBeInTheDocument();
    pick();
    expect(await screen.findByText('The reference image could not be decoded.')).toBeInTheDocument();
    expect(revoke).toHaveBeenCalledWith('blob:first');
    expect(revoke).toHaveBeenCalledWith('blob:bad');
    pick();
    fireEvent.click(await screen.findByRole('button',{name:'Remove reference'}));
    view.unmount();
    expect(revoke).toHaveBeenCalledWith('blob:last');
  } finally {
    URL.createObjectURL = originalCreate; URL.revokeObjectURL = originalRevoke;
    vi.unstubAllGlobals();
  }
});
