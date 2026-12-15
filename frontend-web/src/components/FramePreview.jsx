import { useEffect, useRef, useState } from 'react';
import { requestBlob } from '../api/auth';

// The image endpoint requires the same credentials as the rest of the jobs API.
export default function FramePreview({ jobId, frameId, alt, className, lazy = false, onLoad }) {
  const box = useRef(null);
  const [preview, setPreview] = useState(null);
  const path = `/jobs/${encodeURIComponent(jobId)}/frames/${encodeURIComponent(frameId)}/image`;

  useEffect(() => {
    const controller = new AbortController();
    let url;
    let observer;
    async function load() {
      try {
        const image = await requestBlob(path, { signal: controller.signal });
        if (controller.signal.aborted) return;
        url = URL.createObjectURL(image);
        setPreview({ path, url });
      } catch {
        if (!controller.signal.aborted) setPreview({ path, error: true });
      }
    }

    if (lazy && typeof IntersectionObserver !== 'undefined') {
      // Avoid reading every original when a long job is opened.
      observer = new IntersectionObserver(([entry]) => {
        if (entry.isIntersecting) {
          observer.disconnect();
          load();
        }
      });
      observer.observe(box.current);
    } else {
      load();
    }
    return () => {
      controller.abort();
      observer?.disconnect();
      if (url) URL.revokeObjectURL(url);
    };
  }, [path, lazy]);

  const current = preview?.path === path ? preview : null;
  return (
    <div ref={box} className={className}>
      {current?.url && (
        <img src={current.url} alt={alt} onLoad={onLoad} draggable={false}
          style={{ display: 'block', width: '100%', height: '100%', objectFit: 'cover' }}
          onError={() => setPreview({ path, error: true })} />
      )}
      {current?.error && (
        <span className="frame-thumb-placeholder" style={{ height: '100%' }}>No image data</span>
      )}
    </div>
  );
}
