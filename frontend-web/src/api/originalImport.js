import { authenticatedFetch, request } from './auth';

const cameraPath = (camera) => `/cameras/${encodeURIComponent(camera)}`;
const jobPath = (id) => `/imports/${encodeURIComponent(id)}`;

export function history(signal) {
  return request('/imports', { signal });
}
export function browse(camera, signal, cursor) {
  const query = cursor ? `?cursor=${encodeURIComponent(cursor)}` : '';
  return request(`${cameraPath(camera)}/originals${query}`, { signal });
}
export function start(camera, itemId, signal) {
  return request(`${cameraPath(camera)}/imports`, {
    method: 'POST', body: JSON.stringify({ itemId }), signal,
  });
}
export function change(id, action, signal) {
  return request(`${jobPath(id)}/${action}`, { method: 'POST', signal });
}
export async function media(id, kind, signal) {
  const response = await authenticatedFetch(`${jobPath(id)}/${kind}`, { signal });
  if (!response.ok) {
    const problem = await response.json().catch(() => ({}));
    throw Object.assign(new Error('Media unavailable'), { problem });
  }
  return response;
}
