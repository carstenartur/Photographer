// System diagnostics probe every camera and acquire the same server-side leases
// as previews and profile edits. Coordinate them across mounted components.
const cameraRequests = new Map();
let inventoryRequest = Promise.resolve();

export function runCameraRequest(id, operation) {
  const result = Promise.all([
    cameraRequests.get(id) ?? Promise.resolve(),
    inventoryRequest,
  ]).then(operation);
  const tail = result.catch(() => {});
  cameraRequests.set(id, tail);
  return result.finally(() => {
    if (cameraRequests.get(id) === tail) cameraRequests.delete(id);
  });
}

export function runCameraInventoryRequest(operation) {
  // Capture the current tails before publishing this barrier. Later camera
  // requests wait for this probe; earlier requests can finish without a cycle.
  const result = Promise.all([inventoryRequest, ...cameraRequests.values()]).then(operation);
  inventoryRequest = result.catch(() => {});
  return result;
}
