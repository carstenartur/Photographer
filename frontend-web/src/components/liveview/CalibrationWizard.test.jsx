import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { request } from '../../api/auth';
import CalibrationWizard from './CalibrationWizard';

vi.mock('../../api/auth', () => ({request:vi.fn()}));
afterEach(() => { cleanup(); request.mockReset(); });

const plan = {token:'run',iso:125,aperture:4,original:'1/125',levels:['1/500','1/250']};
const curve = Array.from({length:256},(_,i) => i/255);
const profile = {schema:'photographer.live/1',cameraId:'cam',model:'G5',iso:125,aperture:4,
  errors:[.01,.02,.03],curves:[curve,curve,curve]};
const dark = {shutter:'1/500',first:'01.CR3',second:'02.CR3'};
const flat = {...dark,first:'03.CR3',second:'04.CR3',preview:'/9j/'};

async function prepare() {
  const apply = vi.fn(), pause = vi.fn();
  render(<CalibrationWizard id="cam" apply={apply} pause={pause}/>);
  fireEvent.click(screen.getByText('Plan calibration'));
  fireEvent.click(await screen.findByText(/Lens covered/));
  await screen.findByText(/Lens uncovered/);
  expect(request).toHaveBeenCalledTimes(2);
  expect(pause).toHaveBeenCalledWith(true);
  return {apply,pause};
}

it('waits for uncovering then collects all pairs and applies only the final validated profile', async () => {
  request.mockResolvedValueOnce(plan).mockResolvedValueOnce(dark).mockResolvedValueOnce(flat)
    .mockResolvedValueOnce({...flat,profiles:{sensor:'{}',live:JSON.stringify(profile)}});
  const {apply,pause} = await prepare();
  fireEvent.click(screen.getByText(/Lens uncovered/));
  await screen.findByText('RAW zebra enabled');
  expect(request.mock.calls.slice(1).map(([,options]) => JSON.parse(options.body).step)).toEqual([0,1,2]);
  expect(apply).toHaveBeenCalledWith(profile);
  expect(screen.getByText('live.json')).toHaveAttribute('download','live.json');
  expect(screen.getAllByText('Live frame')).toHaveLength(2);
  expect(pause).toHaveBeenLastCalledWith(false);
});

it('stops at the current pair without applying a profile', async () => {
  let complete;
  request.mockResolvedValueOnce(plan).mockResolvedValueOnce(dark)
    .mockReturnValueOnce(new Promise(resolve => { complete = resolve; })).mockResolvedValueOnce(null);
  const {apply,pause} = await prepare();
  fireEvent.click(screen.getByText(/Lens uncovered/));
  fireEvent.click(screen.getByText('Stop after pair'));
  complete(flat);
  await waitFor(() => expect(pause).toHaveBeenLastCalledWith(false));
  expect(request.mock.calls.at(-1)[0]).toBe('/cameras/cam/calibration/cancel');
  expect(apply).not.toHaveBeenCalled();
});

it('discards failed runs and resumes preview', async () => {
  request.mockResolvedValueOnce(plan).mockResolvedValueOnce(dark).mockRejectedValueOnce(Error('Repeated CR3'));
  const {apply,pause} = await prepare();
  fireEvent.click(screen.getByText(/Lens uncovered/));
  expect(await screen.findByRole('alert')).toHaveTextContent('Repeated CR3');
  expect(apply).not.toHaveBeenCalled();
  expect(pause).toHaveBeenLastCalledWith(false);
});
