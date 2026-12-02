import { request, requestBlob } from './auth';

export function rawFrameSource(jobId, frameId) {
  return `/jobs/${encodeURIComponent(jobId)}/frames/${encodeURIComponent(frameId)}/raw-frames`;
}

export function rawFrameCatalog(source, signal) {
  return request(source, { signal });
}

export function rawFramePreview(source, track, index, size, signal) {
  return requestBlob(`${source}/${index}/preview?${new URLSearchParams({ track, size })}`, { signal });
}

export function rawFrameExport(source, track, first, last, format, signal) {
  return requestBlob(`${source}/export?${new URLSearchParams({ track, first, last, format })}`, { signal });
}
