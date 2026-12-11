import { request } from './auth';
import { runCameraInventoryRequest } from './cameraRequests';

export async function fetchSystemInfo() {
  return runCameraInventoryRequest(() => request('/system/info'));
}
