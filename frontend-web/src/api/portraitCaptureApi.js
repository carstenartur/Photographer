import { request, requestBlob } from './auth';

const base = '/portrait-capture';
const calibration = id => `${base}/calibrations/${encodeURIComponent(id)}`;
const post = body => ({ method: 'POST', body: JSON.stringify(body) });

export const startCalibration = settings => request(`${base}/calibrations`, post(settings));
export const planPortrait = (id, limits) => request(`${calibration(id)}/plan`, post(limits));
export const startPortrait = (id, limits, indices) => request(`${calibration(id)}/final`,
  post({ ...limits, confirmed: true, indices }));
export const renderPortraitRun = (id, signal) =>
  requestBlob(`${base}/runs/${encodeURIComponent(id)}/render`, { method: 'POST', signal });

export async function unpackPortrait(bundle) {
  const { default: JSZip } = await import('jszip');
  const zip = await JSZip.loadAsync(await bundle.arrayBuffer());
  const [original, portrait, report] = await Promise.all([
    zip.file('reference.png').async('blob'), zip.file('portrait.png').async('blob'),
    zip.file('report.json').async('string'),
  ]);
  return { bundle, report: JSON.parse(report), original: original.slice(0, original.size, 'image/png'),
    portrait: portrait.slice(0, portrait.size, 'image/png') };
}
