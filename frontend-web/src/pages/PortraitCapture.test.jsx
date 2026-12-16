import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import JSZip from 'jszip';
import { request, requestBlob } from '../api/auth';
import HyperrealPortrait from './HyperrealPortrait';

vi.mock('../api/auth', () => ({ request: vi.fn(), requestBlob: vi.fn() }));
vi.mock('../api/jobApi', () => ({ getAllJobs: vi.fn().mockResolvedValue([]) }));

const calibration = { id: 'test-run', cameraId: 'cam', portraitPhase: 'CALIBRATION',
  status: 'COMPLETED', completedFrames: 8 };
const finalRun = { id: 'final-run', cameraId: 'cam', portraitPhase: 'FINAL', calibrationId: 'test-run',
  status: 'COMPLETED', completedFrames: 2, windowMillis: 710 };
const plan = { calibrationId: 'test-run', cameraId: 'cam', ready: true, reason: 'All requirements covered',
  deferred: true, baseEv: 0, focusStep: 1, positions: 4, offsets: [0, 1 / 3], settleMillis: 100,
  shots: [{ index: 0, position: 0, evOffset: 0, areas: ['NOSE_SHADOWS', 'NOSE_HIGHLIGHTS'] },
    { index: 7, position: 3, evOffset: 1 / 3, areas: ['HAIR_SHADOWS', 'NECK_SHADOWS'] }],
  missing: [], estimatedMillis: 800 };
const check = { focus: true, exposureStatus: 'AVAILABLE', exposure: { currentEv: 0, supportedEv: [0, 1 / 3] } };
const mockRequests = overrides => {
  const values = {
    '/cameras': [{ id: 'cam', name: 'Test camera' }],
    '/capture-recipes/runs': [calibration],
    '/capture-recipes/runs/test-run': calibration,
    '/capture-recipes/capabilities/cam': check,
    '/cameras/cam/liveview': { data: 'AAAA', contentType: 'image/png' },
    '/portrait-capture/calibrations': calibration,
    '/portrait-capture/calibrations/test-run/plan': plan,
    '/portrait-capture/calibrations/test-run/final': finalRun,
    ...overrides,
  };
  request.mockImplementation(async path => {
    if (!(path in values)) throw new Error('Unexpected request ' + path);
    return values[path];
  });
};
const button = name => screen.getByRole('button', { name });
const click = async name => fireEvent.click(await screen.findByRole('button', { name }));
const change = (label, value) => fireEvent.change(screen.getByLabelText(label), { target: { value } });
const open = async () => {
  render(<HyperrealPortrait />);
  await click(/Use camera/);
  await screen.findByText('Test camera');
};
const load = async () => {
  await open();
  change(/Calibration or final run ID/, 'test-run');
  await click('Open series');
};
const posts = () => request.mock.calls.filter(([, options]) => options?.method === 'POST')
  .map(([path, options]) => [path, options.body && JSON.parse(options.body)]);

beforeEach(() => {
  mockRequests();
  URL.createObjectURL = vi.fn(() => 'blob:portrait');
  URL.revokeObjectURL = vi.fn();
});
afterEach(() => { cleanup(); vi.clearAllMocks(); });

it('takes test photos separately, confirms the exact plan and renders only the fresh final series', async () => {
  const zip = new JSZip();
  zip.file('reference.png', 'before');
  zip.file('portrait.png', 'after');
  zip.file('report.json', JSON.stringify({ width: 640, height: 480, reference: 1,
    frames: [{ position: 1, use: 'REFERENCE', focus: 0, ev: 0 }, { position: 2, use: 'CONTRIBUTED', focus: 3, ev: 1 / 3 }],
    source: 'RGB16', settings: { doubleSize: false }, blendedPixels: 100, rejectedChanges: 4,
    clippedPixels: 0, unresolvedAreas: ['NECK'], liftedPixels: 8, shadowPixels: 13,
    focusAreas: [{ area: 'NECK', x: 120, y: 380, state: 'SOFT', peakFrame: 2, comparableFrames: 2 }] }));
  requestBlob.mockResolvedValue({ arrayBuffer: () => zip.generateAsync({ type: 'arraybuffer' }) });
  await open();
  change('Camera', 'cam');
  await click('Check camera');
  await screen.findByLabelText(/Additional EV offset 1/);
  expect(posts()).toEqual([]);
  await click('Capture 8 test photos');
  await click('Calculate plan');
  expect(await screen.findByText(/hair, neck/)).toBeVisible();
  expect(button('Capture final series')).toBeDisabled();
  expect(posts()).toEqual([
    ['/portrait-capture/calibrations', { cameraId: 'cam', positions: 4, focusStep: 1, offsets: [0, 1 / 3], settleMillis: 100 }],
    ['/portrait-capture/calibrations/test-run/plan', { maxMillis: 3000, maxFrames: 12 }],
  ]);
  fireEvent.click(screen.getByRole('checkbox'));
  await click('Check preview');
  expect(await screen.findByAltText(/Camera snapshot/)).toBeVisible();
  expect(button('Capture final series')).toBeDisabled();
  fireEvent.click(screen.getByRole('checkbox'));
  await click('Capture final series');
  expect(await screen.findByText(/710 ms between/)).toBeVisible();
  expect(posts().at(-1)).toEqual(['/portrait-capture/calibrations/test-run/final',
    { maxMillis: 3000, maxFrames: 12, indices: [0, 7], confirmed: true }]);
  await click('Render final portrait');
  expect(await screen.findByAltText('Hyperreal result')).toBeVisible();
  expect(requestBlob).toHaveBeenCalledWith('/portrait-capture/runs/final-run/render', expect.objectContaining({ method: 'POST' }));
  expect(screen.getByText(/8 of 13 dark/)).toBeVisible();
  expect(screen.getByRole('alert')).toHaveTextContent('Neck');
  expect(button(/1 · Neck/)).toBeDisabled();
  await click('Reuse calibration');
  expect(await screen.findByRole('button', { name: 'Calculate plan' })).toBeVisible();
  expect(screen.queryByAltText('Hyperreal result')).toBeNull();
  expect(posts()).toHaveLength(3);
});

it('invalidates a confirmed plan after a budget change and blocks unresolved coverage', async () => {
  await load();
  await click('Calculate plan');
  fireEvent.click(await screen.findByRole('checkbox'));
  expect(button('Capture final series')).toBeEnabled();
  change('Maximum time (ms)', '450');
  expect(screen.queryByRole('button', { name: 'Capture final series' })).toBeNull();
  mockRequests({ '/portrait-capture/calibrations/test-run/plan': {
    ...plan, ready: false, missing: ['NOSE_SHADOWS'], reason: 'No plan within the time budget',
  } });
  await click('Calculate plan');
  expect(await screen.findByText(/Missing detail in nose shadows/)).toBeVisible();
  expect(screen.queryByRole('button', { name: 'Capture final series' })).toBeNull();
  expect(posts().at(-1)[1]).toEqual({ maxMillis: 450, maxFrames: 12 });
});

it('polls the saved run after cancellation without retriggering a shutter', async () => {
  mockRequests({ '/capture-recipes/runs/test-run': { ...calibration, status: 'RUNNING' },
    '/capture-recipes/runs/test-run/cancel': null });
  await load();
  await click('Cancel series');
  expect(await screen.findByRole('button', { name: 'Cancellation requested' })).toBeDisabled();
  mockRequests({ '/capture-recipes/runs/test-run': {
    ...calibration, status: 'FAILED', failureCode: 'EXPOSURE_RESTORE_FAILED',
  } });
  await waitFor(() => expect(screen.getByRole('alert')).toHaveTextContent('Could not restore exposure compensation'), { timeout: 2500 });
  expect(screen.queryByRole('button', { name: 'Calculate plan' })).toBeNull();
  expect(posts()).toEqual([['/capture-recipes/runs/test-run/cancel', undefined]]);
});

it('refuses unsupported controls and unrelated run IDs', async () => {
  mockRequests({ '/capture-recipes/capabilities/cam': { ...check, focus: false },
    '/capture-recipes/runs/not-a-portrait': { ...calibration, portraitPhase: null } });
  await open();
  change('Camera', 'cam');
  await click('Check camera');
  expect(await screen.findByRole('alert')).toHaveTextContent('relative focus');
  expect(screen.queryByRole('button', { name: /test photos/ })).toBeNull();
  change(/Calibration or final run ID/, 'not-a-portrait');
  await click('Open series');
  expect(await screen.findByText(/Choose a portrait calibration/)).toBeVisible();
  expect(posts()).toEqual([]);
});

it('keeps new run information when a stale history request returns and never reloads a capture automatically', async () => {
  const prior = Promise.withResolvers();
  mockRequests({ '/capture-recipes/runs': prior.promise });
  await load();
  await click('Return to setup');
  await act(async () => prior.resolve([{ ...calibration, status: 'RUNNING' }]));
  expect(screen.getByRole('option', { name: /Test series/ })).toHaveTextContent('Completed');
  expect(posts()).toEqual([]);
});
