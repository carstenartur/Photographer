import { render, screen, fireEvent } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import StackGallery from './StackGallery';

vi.mock('../api/jobApi', () => ({ getAllJobs: vi.fn().mockResolvedValue([
  { id: 'job', status: 'COMPLETED', frames: Array.from({ length: 12 }, (_, index) => `frame-${index}`) },
]) }));
vi.mock('../components/RawFrameBrowser', () => ({ default: ({ jobId, frameId }) => <p>Selected {jobId}/{frameId}</p> }));

it('opens a RAW capture beyond the nine overview placeholders', async () => {
  render(<StackGallery />);
  fireEvent.click(await screen.findByRole('button', { name: 'Inspect RAW frames' }));
  fireEvent.change(screen.getByLabelText('Captured file'), { target: { value: 'frame-11' } });
  expect(screen.getByText('Selected job/frame-11')).toBeInTheDocument();
});
