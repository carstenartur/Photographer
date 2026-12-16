import { useEffect, useRef, useState } from 'react';
import { getAllJobs } from '../api/jobApi';
import { authenticatedFetch, requestBlob } from '../api/auth';
import FocusAreaPicker from '../components/FocusAreaPicker';
import FramePreview from '../components/FramePreview';
import RawFrameBrowser from '../components/RawFrameBrowser';

const ANALYSIS_BASE = (import.meta.env.VITE_ANALYSIS_URL || '').replace(/\/$/, '');

export default function StackGallery() {
  const [completedJobs, setCompletedJobs] = useState([]);
  const [rawJob, setRawJob] = useState(null);
  const [selectedCaptureId, setSelectedCaptureId] = useState('');
  const [error, setError]                 = useState(null);
  const [selectedJob, setSelectedJob]     = useState(null);
  const [mergedImage, setMergedImage]     = useState(null); // object URL of merged PNG
  const [mergeDetails, setMergeDetails]   = useState(null);
  const [areaJob, setAreaJob] = useState(null);
  const [fusion, setFusion] = useState('PIXEL');
  const [merging, setMerging]             = useState(false);
  const [zipLibLoading, setZipLibLoading] = useState(false);
  const [sliderPos, setSliderPos]         = useState(50); // percent 0–100
  const sliderRef = useRef(null);
  // Track the current object URL so we can revoke it when replacing or unmounting
  const mergedImageUrlRef = useRef(null);

  useEffect(() => {
    getAllJobs()
      .then((jobs) => setCompletedJobs((jobs || []).filter((j) => j.status === 'COMPLETED')))
      .catch(() => setError('Failed to load jobs.'));
  }, []);

  // Revoke the previous merged image object URL to avoid memory leaks
  useEffect(() => {
    return () => {
      if (mergedImageUrlRef.current) {
        URL.revokeObjectURL(mergedImageUrlRef.current);
        mergedImageUrlRef.current = null;
      }
    };
  }, []);

  function setMergedImageUrl(blob) {
    if (mergedImageUrlRef.current) {
      URL.revokeObjectURL(mergedImageUrlRef.current);
    }
    const url = blob ? URL.createObjectURL(blob) : null;
    mergedImageUrlRef.current = url;
    setMergedImage(url);
  }

  async function showResult(response, grid) {
    if (fusion !== 'PIXEL' && response.headers.get('X-Photographer-Stack-Fusion') !== fusion) {
      throw new Error(`The analysis service did not confirm ${fusion.toLowerCase()} fusion. Check the service version and response headers.`);
    }
    const selection = response.headers.get('X-Photographer-Stack-Selection');
    const indices = response.headers.get('X-Photographer-Stack-Indices');
    if (grid && (!indices || !['REDUCED', 'UNRESOLVED', 'SEARCH_LIMIT', 'ALL'].includes(selection))) {
      throw new Error('The analysis service did not confirm the requested focus areas.');
    }
    const blob = await response.blob();
    setMergeDetails({
      selection,
      indices: indices?.split(',').map((index) => Number(index) + 1),
      source: response.headers.get('X-Photographer-Stack-Source'),
      frames: Number(response.headers.get('X-Photographer-Stack-Frame-Count')),
      adjusted: response.headers.get('X-Photographer-Stack-Adjusted'),
      local: response.headers.get('X-Photographer-Stack-Local'),
    });
    setMergedImageUrl(blob);
  }

  // ── Merge stack via analysis-service ────────────────────────────────────────
  async function handleMergeStack(job, grid) {
    setError(null);
    setMergedImageUrl(null);
    setMergeDetails(null);
    setSelectedJob(job);
    setMerging(true);
    const id = encodeURIComponent(job.id);
    const options = new URLSearchParams();
    if (fusion !== 'PIXEL') options.set('fusion', fusion);
    if (grid) options.set('sml', grid.join(','));
    const query = options.size ? `?${options}` : '';
    try {
      if (!import.meta.env.VITE_ANALYSIS_URL) {
        const result = await authenticatedFetch(
          `/analysis/merge-stored-stack/${id}${query}`, { method: 'POST' },
        );
        if (!result.ok) {
          const body = await result.text().catch(() => '');
          throw new Error(`Merge failed: ${result.status} ${body}`);
        }
        await showResult(result, grid);
        return;
      }

      // Try to retrieve a cached merge result first
      const cachedRes = await fetch(`${ANALYSIS_BASE}/analysis/merge-result/${id}${query}`, {
        credentials: 'include',
      });
      if (cachedRes.ok) {
        await showResult(cachedRes, grid);
        return;
      }

      // No cache — fetch the export ZIP and unpack it with JSZip
      const exportRes = await authenticatedFetch(`/jobs/${id}/export`);
      if (!exportRes.ok) {
        throw new Error(`Export failed: ${exportRes.statusText}`);
      }

      const zipArrayBuffer = await exportRes.arrayBuffer();
      setZipLibLoading(true);
      let JSZip;
      try {
        ({ default: JSZip } = await import('jszip'));
      } finally {
        // Clear the "Loading merge tools…" status as soon as the dynamic
        // import resolves (or fails), so the button label correctly
        // transitions to the unzip / upload / merge phase below instead of
        // staying on "Loading merge tools…" for the rest of the flow.
        setZipLibLoading(false);
      }
      const zip     = await JSZip.loadAsync(zipArrayBuffer);
      const entries = Object.values(zip.files).filter((f) => !f.dir);

      if (entries.length < 2) {
        throw new Error('At least 2 frames are required for merging');
      }

      const formData = new FormData();
      for (const entry of entries) {
        const bytes = await entry.async('blob');
        formData.append('frames', bytes, entry.name);
      }

      const params = new URLSearchParams(query);
      params.set('jobId', job.id);
      const mergeRes = await fetch(`${ANALYSIS_BASE}/analysis/merge-stack?${params}`, {
        method: 'POST',
        credentials: 'include',
        body: formData,
      });
      if (!mergeRes.ok) {
        const body = await mergeRes.text().catch(() => '');
        throw new Error(`Merge failed: ${mergeRes.status} ${body}`);
      }
      await showResult(mergeRes, grid);
    } catch (err) {
      setError(`Merge error: ${err.message}`);
    } finally {
      // Defensive reset: if the dynamic import threw before reaching the
      // inner finally, the flag may still be true.
      setZipLibLoading(false);
      setMerging(false);
    }
  }

  // ── Download merged PNG ──────────────────────────────────────────────────────
  function handleDownloadMerged() {
    if (!mergedImage || !selectedJob) return;
    const a     = document.createElement('a');
    a.href      = mergedImage;
    a.download  = `merged-stack-${selectedJob.id.substring(0, 8)}${fusion === 'PIXEL' ? '' : '-' + fusion.toLowerCase()}${mergeDetails?.selection ? '-sml' : ''}.png`;
    a.click();
  }

  // ── Download frames as ZIP ───────────────────────────────────────────────────
  async function handleDownloadZip(jobId) {
    try {
      const blob = await requestBlob(`/jobs/${jobId}/export`);
      const url      = URL.createObjectURL(blob);
      const a        = document.createElement('a');
      a.href         = url;
      a.download     = `job-${jobId.substring(0, 8)}-frames.zip`;
      a.click();
      // Delay revocation to give the browser time to initiate the download
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (err) {
      setError(`Download error: ${err.message}`);
    }
  }

  // ── Before/After slider drag handling ────────────────────────────────────────
  function handleSliderMouseMove(e) {
    if (!sliderRef.current) return;
    const rect = sliderRef.current.getBoundingClientRect();
    const x    = Math.max(0, Math.min(e.clientX - rect.left, rect.width));
    setSliderPos((x / rect.width) * 100);
  }

  return (
    <div className="page">
      <div className="page-header">
        <h1>Stack Gallery</h1>
      </div>

      {error && <p className="error">{error}</p>}

      {completedJobs.length > 0 && (
        <div className="form-card">
          <label>Focus fusion
            <select value={fusion} disabled={merging} onChange={(event) => {
              setFusion(event.target.value);
              setMergedImageUrl(null);
              setMergeDetails(null);
              setError(null);
            }}>
              <option value="PIXEL">Pixel · classic</option>
              <option value="REGIONAL">Regional · reduce noise</option>
              <option value="ADAPTIVE">Adaptive · align and blend</option>
              <option value="ADAPTIVE_GUARDED">Adaptive · suppress double edges</option>
              <option value="ADAPTIVE_AUTO">Adaptive · correct clear movement only</option>
              <option value="ADAPTIVE_FIXED">Adaptive · already aligned</option>
            </select>
          </label>
          {fusion === 'ADAPTIVE' && (
            <p className="card-label">
              For a stationary subject. Corrects shifts and focus breathing against the first frame.
              When only small areas match, it aligns those areas to their first clear appearance.
              Moving subjects can still produce double edges.
            </p>
          )}
          {fusion === 'ADAPTIVE_GUARDED' && (
            <p className="card-label">Use a sharp first frame. Restore its edges where the blend shows a second contour.</p>
          )}
          {fusion === 'ADAPTIVE_AUTO' && (
            <p className="card-label">Corrects clear whole-frame shifts and scale changes.
              Leaves small offsets and local movement alone.</p>
          )}
          {fusion === 'ADAPTIVE_FIXED' && (
            <p className="card-label">Keeps the original pixel positions. Use for frames aligned in advance.</p>
          )}
          {fusion === 'REGIONAL' && (
            <p className="card-label">
              Best for aligned frames with consistent exposure. Movement can cause double edges.
            </p>
          )}
        </div>
      )}

      {completedJobs.length === 0 ? (
        <p className="empty">No completed jobs yet.</p>
      ) : (
        <div className="card-grid">
          {completedJobs.map((job) => (
            <div key={job.id} className="card">
              <h3 title={job.id}>Job {job.id.substring(0, 8)}…</h3>

              {/* Thumbnail grid */}
              <div className="gallery-thumbnails">
                {(job.frames || []).slice(0, 9).map((fid, idx) => (
                  <div
                    key={fid}
                    className="gallery-thumb"
                    title={`Frame ${idx + 1}: ${fid}`}
                  >
                    <span className="gallery-thumb-label">{idx + 1}</span>
                  </div>
                ))}
                {(job.frames || []).length > 9 && (
                  <div className="gallery-thumb gallery-thumb-more">
                    +{job.frames.length - 9}
                  </div>
                )}
              </div>

              <p className="card-label">
                {job.frames?.length ?? 0} frame{job.frames?.length !== 1 ? 's' : ''}
                {job.completedAt
                  ? ` · completed ${new Date(job.completedAt).toLocaleDateString()}`
                  : ''}
              </p>

              <div className="card-actions stack-actions">
                <button className="btn btn-small" disabled={!job.frames?.length}
                  onClick={() => { setRawJob(job); setSelectedCaptureId(job.frames[0]); }}>
                  Inspect RAW frames
                </button>
                <button
                  className="btn btn-primary btn-small"
                  onClick={() => handleMergeStack(job)}
                  disabled={merging || zipLibLoading}
                >
                  {(zipLibLoading && selectedJob?.id === job.id)
                    ? 'Loading merge tools…'
                    : (merging && selectedJob?.id === job.id ? 'Merging…' : 'Merge Stack')}
                </button>
                <button className="btn btn-small" disabled={merging || !(job.frames?.length >= 2)}
                  onClick={() => setAreaJob(job)}>Choose focus areas</button>
                <button
                  className="btn btn-small"
                  onClick={() => handleDownloadZip(job.id)}
                >
                  Download ZIP
                </button>
              </div>
            </div>
          ))}
        </div>
      )}

      {areaJob && <FocusAreaPicker key={areaJob.id} job={areaJob} busy={merging}
        onMerge={handleMergeStack} onClose={() => setAreaJob(null)} />}

      {rawJob && <section className="form-card">
        <h2>RAW frames · Job {rawJob.id.substring(0, 8)}</h2>
        <label>Captured file<select value={selectedCaptureId} onChange={(event) => setSelectedCaptureId(event.target.value)}>
          {(rawJob.frames || []).map((id, index) => <option value={id} key={id}>Capture {index + 1}</option>)}
        </select></label>
        <RawFrameBrowser key={`${rawJob.id}/${selectedCaptureId}`} jobId={rawJob.id} frameId={selectedCaptureId} />
        <button className="btn" onClick={() => setRawJob(null)}>Close RAW frames</button>
      </section>}

      {/* Before / After comparison panel */}
      {selectedJob && mergedImage && (
        <div className="before-after-panel">
          <h2>
            Before / After — Job {selectedJob.id.substring(0, 8)}…
          </h2>
          <p className="card-label">Drag the slider to compare first frame vs. merged result.</p>
          {mergeDetails?.source === 'RAW' && <p className="card-label">Developed from camera RAW.</p>}
          {mergeDetails?.source === 'EMBEDDED_PREVIEW' && (
            <p className="card-label">Merged from embedded previews.</p>
          )}
          {mergeDetails?.selection && (
            <p className="card-label">
              {mergeDetails.selection === 'REDUCED' && `SML selected ${mergeDetails.frames === 1 ? 'frame' : 'frames'} ${mergeDetails.indices.join(', ')}.`}
              {mergeDetails.selection === 'UNRESOLVED' && 'Unclear focus peaks. Used all frames.'}
              {mergeDetails.selection === 'SEARCH_LIMIT' && 'Selection search limit reached. Used all frames.'}
              {mergeDetails.selection === 'ALL' && 'All frames were needed for the marked areas.'}
            </p>
          )}
          {['ADAPTIVE', 'ADAPTIVE_AUTO', 'ADAPTIVE_GUARDED'].includes(fusion) && mergeDetails?.adjusted != null && mergeDetails.frames > 1 && (
            <p className="card-label">
              Alignment changed {mergeDetails.adjusted} of {mergeDetails.frames - 1} frames after the reference.
              {Number(mergeDetails.local) > 0 && ` Local corrections only in ${mergeDetails.local} of those frames.`}
            </p>
          )}
          {mergeDetails?.frames > 0 && mergeDetails.frames < (selectedJob.frames?.length ?? 0) && (
            <p className="card-label">
              Used {mergeDetails.frames} of {selectedJob.frames.length} captured frames.
            </p>
          )}

          <div
            ref={sliderRef}
            className="ba-container"
            onMouseMove={handleSliderMouseMove}
            onTouchMove={(e) => {
              const touch = e.touches[0];
              if (!sliderRef.current) return;
              const rect = sliderRef.current.getBoundingClientRect();
              const x = Math.max(0, Math.min(touch.clientX - rect.left, rect.width));
              setSliderPos((x / rect.width) * 100);
            }}
          >
            <FramePreview className="ba-before" jobId={selectedJob.id}
              frameId={selectedJob.frames[0]} alt="First captured frame" />

            {/* "After" — merged result, clipped to the right of the slider */}
            <div
              className="ba-after"
              style={{
                backgroundImage: `url(${mergedImage})`,
                backgroundSize: 'cover',
                backgroundPosition: 'center',
                clipPath: `inset(0 0 0 ${sliderPos}%)`,
              }}
            />

            {/* Drag handle */}
            <div
              className="ba-handle"
              style={{ left: `${sliderPos}%` }}
              aria-label="Drag to compare before and after"
            >
              <div className="ba-handle-line" />
              <div className="ba-handle-circle">◀▶</div>
            </div>
          </div>

          <div style={{ display: 'flex', gap: '0.75rem', marginTop: '1rem' }}>
            <button className="btn btn-primary" onClick={handleDownloadMerged}>
              Download Merged PNG
            </button>
            <button
              className="btn btn-secondary"
              onClick={() => {
                setMergedImageUrl(null);
                setSelectedJob(null);
              }}
            >
              Close
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
