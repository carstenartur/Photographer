import { request, requestBlob } from './auth';

const base = '/capture-recipes';
export const getCaptureRecipes = (options) => request(base, options);
export const saveCaptureRecipe = (recipe) => request(base, { method: 'POST', body: JSON.stringify(recipe) });
export const deleteCaptureRecipe = (id) => request(`${base}/${encodeURIComponent(id)}`, { method: 'DELETE' });
export const startCaptureRecipe = (id, cameraId) => request(`${base}/${encodeURIComponent(id)}/runs`, {
  method: 'POST', body: JSON.stringify({ cameraId }),
});
export const getRecipeRuns = (options) => request(`${base}/runs`, options);
export const getRecipeRun = (id, options) => request(`${base}/runs/${encodeURIComponent(id)}`, options);
export const cancelRecipeRun = (id) => request(`${base}/runs/${encodeURIComponent(id)}/cancel`, { method: 'POST' });
export const getRecipeCapabilities = (id, options) => request(`${base}/capabilities/${encodeURIComponent(id)}`, options);
export const downloadRecipeOriginal = (runId, frameId) => requestBlob(
  `${base}/runs/${encodeURIComponent(runId)}/frames/${encodeURIComponent(frameId)}/original`,
);
