import { act,renderHook,cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import { request } from '../../api/auth';
import { useCalibration } from './useCalibration';
import CalibrationWizard from './CalibrationWizard';

vi.mock('../../api/auth', () => ({request:vi.fn()}));
afterEach(() => { cleanup(); request.mockReset(); });

const plan = {token:'run',iso:125,aperture:4,original:'1/125',isos:[125],steps:[{iso:125,dark:true},{iso:125},{iso:125}]};
const curve = Array.from({length:256},(_,i) => i/255);
const profile = {schema:'photographer.live/1',cameraId:'cam',model:'G5',iso:125,aperture:4,
  errors:[.01,.02,.03],curves:[curve,curve,curve]};
const dark = {next:1,shutter:'1/500',first:'01.CR3',second:'02.CR3'};
const flat = {...dark,next:2,first:'03.CR3',second:'04.CR3',preview:'/9j/'};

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
    .mockResolvedValueOnce({...flat,next:3,profiles:{sensor:'{}',live:JSON.stringify(profile)}});
  const {apply,pause} = await prepare();
  fireEvent.click(screen.getByText(/Lens uncovered/));
  await screen.findByText('ISO 125 saved on server');
  expect(request.mock.calls.slice(1).map(([,options]) => JSON.parse(options.body).step)).toEqual([0,1,2]);
  expect(apply).toHaveBeenCalledWith(profile);
  expect(screen.getByText('live-125.json')).toHaveAttribute('download','live-125.json');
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

it('takes every dark before the only pause and reports failed and saved ISO levels separately', async () => {
  const all = {...plan, isos:[125,250],steps:[{iso:125,dark:true},{iso:250,dark:true},{iso:125},{iso:250}]};
  request.mockResolvedValueOnce(all).mockResolvedValueOnce(dark).mockResolvedValueOnce({...dark,next:2})
    .mockResolvedValueOnce({...flat,next:3,profiles:{sensor:'{}',live:JSON.stringify(profile)}})
    .mockResolvedValueOnce({...flat,next:4,rejection:'Insufficient range'});
  render(<CalibrationWizard id="cam" apply={vi.fn()} pause={vi.fn()}/>);
  fireEvent.click(screen.getByRole('checkbox',{name:/All advertised/}));
  fireEvent.click(screen.getByText('Plan calibration'));
  fireEvent.click(await screen.findByText(/Lens covered/));
  const resume = await screen.findByText(/Lens uncovered/);
  expect(request.mock.calls[0][0]).toMatch(/plan-all$/);
  expect(request).toHaveBeenCalledTimes(3);
  fireEvent.click(resume);
  await screen.findByText(/ISO 250 skipped/);
  expect(screen.getByText('ISO 125 saved on server')).toBeInTheDocument();
});

it('stops using a previous profile if aperture changes and rejects mismatched ISO', async () => {
  vi.useFakeTimers();
  try {
    const data = {iso:125,aperture:4,profiles:{live:JSON.stringify(profile)}};
    request.mockResolvedValueOnce(data).mockResolvedValueOnce({...data,aperture:5.6})
      .mockResolvedValueOnce({...data,iso:250}).mockResolvedValueOnce(data).mockRejectedValueOnce(Error());
    const {result} = renderHook(() => useCalibration('cam',true));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(result.current.profile.iso).toBe(125);
    for (const active of [false,false,true,false]) {
      await act(() => vi.advanceTimersByTimeAsync(1000));
      expect(Boolean(result.current)).toBe(active);
    }
  } finally { vi.useRealTimers(); }
});

it('plans an adaptive subset for selected apertures and optical zoom positions', async () => {
  request.mockResolvedValueOnce({apertures:[2.8,4],focalLengths:{10:8.8},zoom:{min:0,max:100,step:5,value:10}})
    .mockResolvedValueOnce(plan).mockResolvedValueOnce(null);
  render(<CalibrationWizard id="cam" apply={vi.fn()} pause={vi.fn()}/>);
  fireEvent.click(screen.getByText('Read lens settings'));
  fireEvent.click(await screen.findByLabelText('f/4'));
  fireEvent.change(screen.getByRole('textbox'),{target:{value:'25'}});
  fireEvent.click(screen.getByText('Add 8.8 mm (position 10)'));
  fireEvent.click(screen.getByLabelText(/Adaptive repeat/));
  fireEvent.click(screen.getByText('Plan calibration'));
  await screen.findByText(/Lens covered/);
  expect(request.mock.calls[1][0]).toBe('/cameras/cam/calibration/plan-selected');
  expect(JSON.parse(request.mock.calls[1][1].body)).toEqual({all:false,adaptive:true,apertures:[4],positions:[25,10]});
});
