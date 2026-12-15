import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import JSZip from 'jszip';
import { requestBlob } from '../api/auth';
import { getAllJobs } from '../api/jobApi';
import HyperrealPortrait from './HyperrealPortrait';

vi.mock('../api/auth', () => ({ requestBlob: vi.fn() }));
vi.mock('../api/jobApi', () => ({ getAllJobs: vi.fn() }));
vi.mock('../components/FramePreview', () => ({ default: ({ frameId }) => <span>{frameId}</span> }));

beforeEach(() => {
  getAllJobs.mockResolvedValue([]);
  URL.createObjectURL = vi.fn(() => 'blob:portrait');
  URL.revokeObjectURL = vi.fn();
});
afterEach(() => { cleanup(); vi.clearAllMocks(); });

const upload = count => fireEvent.change(screen.getByLabelText(/JPEG, PNG/), {
  target: { files: Array.from({ length: count }, (_, i) => new File(['x'], i + '.jpg')) },
});
const button = name => screen.getByRole('button', { name });

it('sends the chosen expression, displays the comparison and clears obsolete results', async () => {
  const zip = new JSZip();
  zip.file('reference.png', 'left');
  zip.file('portrait.png', 'right');
  zip.file('report.json', JSON.stringify({ width: 640, height: 480, reference: 2,
    frames: [{ position: 1, use: 'MOTION' }, { position: 2, use: 'REFERENCE' }], source: 'RASTER',
    settings: { doubleSize: false }, blendedPixels: 0, rejectedEdges: 0, rejectedChanges: 0, clippedPixels: 0 }));
  requestBlob.mockResolvedValue({ arrayBuffer: () => zip.generateAsync({ type: 'arraybuffer' }) });
  render(<HyperrealPortrait />);
  upload(2);
  expect(screen.getByRole('checkbox')).toBeDisabled();
  fireEvent.click(button('Use frame 2'));
  fireEvent.click(button('Create portrait'));
  expect(await screen.findByText(/Reference only/)).toBeVisible();
  const [path, { body }] = requestBlob.mock.calls[0];
  expect(path).toBe('/analysis/hyperreal-portrait');
  expect(body.getAll('frames').map(file => file.name)).toEqual(['0.jpg', '1.jpg']);
  expect(body.get('reference')).toBe('2');
  expect(body.has('jobId')).toBe(false);
  fireEvent.click(button('Actual pixels'));
  expect(button('Fit image')).toHaveAttribute('aria-pressed', 'true');
  fireEvent.change(screen.getByLabelText('Texture'), { target: { value: '52' } });
  expect(screen.queryByAltText('Hyperreal result')).toBeNull();
  expect(URL.revokeObjectURL).toHaveBeenCalled();
});

it('switches to a completed job, resets the pin and explains a refused 2× request', async () => {
  getAllJobs.mockResolvedValue([{ id: 'job123', status: 'COMPLETED', frames: ['a', 'b', 'c'] },
    { id: 'running', status: 'RUNNING', frames: ['d'] }]);
  requestBlob.mockRejectedValue(new Error('Too little subpixel diversity'));
  render(<HyperrealPortrait />);
  upload(1);
  fireEvent.click(button('Use frame 1'));
  await screen.findByRole('option', { name: /job123/ });
  expect(screen.getAllByRole('option')).toHaveLength(2);
  fireEvent.change(screen.getByRole('combobox'), { target: { value: 'job123' } });
  fireEvent.click(screen.getByRole('checkbox'));
  fireEvent.click(button('Create portrait'));
  expect(await screen.findByRole('alert')).toHaveTextContent('Too little subpixel diversity');
  const body = requestBlob.mock.calls[0][1].body;
  expect(body.get('reference')).toBe('0');
  expect(body.get('jobId')).toBe('job123');
  expect(body.get('doubleSize')).toBe('true');
  expect(body.has('frames')).toBe(false);
});

it('blocks excess input and aborts work when leaving the page', async () => {
  requestBlob.mockReturnValue(new Promise(() => {}));
  const view = render(<HyperrealPortrait />);
  expect(button('Create portrait')).toBeDisabled();
  upload(13);
  expect(button('Create portrait')).toBeDisabled();
  upload(3);
  fireEvent.change(screen.getByLabelText('Frame blend'), { target: { value: '0' } });
  expect(screen.getByRole('checkbox')).toBeDisabled();
  fireEvent.click(button('Create portrait'));
  await waitFor(() => expect(requestBlob).toHaveBeenCalledOnce());
  view.unmount();
  expect(requestBlob.mock.calls[0][1].signal.aborted).toBe(true);
});
