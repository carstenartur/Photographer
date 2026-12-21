import { cleanup,fireEvent,render,screen } from '@testing-library/react';
import {afterEach,expect,it,vi} from 'vitest';
import {request} from '../../api/auth';
import ProfileLibrary from './ProfileLibrary';

vi.mock('../../api/auth', () => ({request:vi.fn()}));
afterEach(cleanup);

it('compares measurements in the same setup and requires confirmation for rollback', async () => {
  const row = {body:'camera',iso:125,aperture:4,metrics:{model:'G5',bits:14,range:[10,11,11,10]},
    checks:6,error:.03,maximum:.06,measured:10000};
  request.mockResolvedValueOnce([{...row,active:true,version:'a'},{...row,active:false,version:'b'}])
    .mockResolvedValueOnce([]);
  render(<ProfileLibrary id="cam"/>);
  fireEvent.click(screen.getByText('Calibration library'));
  fireEvent.click(await screen.findByText('Restore'));
  expect(request).toHaveBeenCalledTimes(1);
  fireEvent.click(screen.getByText('Confirm restore'));
  await screen.findByText(/No server profiles/);
  expect(request.mock.calls[1][0]).toBe('/cameras/cam/calibration/restore');
  expect(JSON.parse(request.mock.calls[1][1].body).version).toBe('b');
});
