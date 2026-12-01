import { useEffect, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import * as api from '../api/originalImport';
import './OriginalImport.css';

const active = ['QUEUED', 'TRANSFERRING', 'PUBLISHING'];
const reasons = {
  MEDIA_UNSUPPORTED: 'This transport does not provide bounded original-file access.',
  CAMERA_BUSY: 'Another workflow is using this camera.',
  CAMERA_UNAVAILABLE: 'The camera could not provide the selected media. Check the connection and camera mode.',
  SOURCE_CHANGED: 'This profile now points to a different camera. Browse the card again.',
  TRANSFER_TIMEOUT: 'The import reached its transfer deadline. Retry after checking the connection.',
  NOT_FOUND: 'This selection has expired. Browse the card again.',
  INTEGRITY: 'The source changed or failed an integrity check. Browse the card again.',
  INTERRUPTED: 'The transfer was interrupted. Retry to read from the beginning.',
  PREVIEW_UNAVAILABLE: 'This original has no available embedded JPEG preview.',
  STORAGE: 'The local store could not finish writing or verifying the file.',
  STORE_UNAVAILABLE: 'The local import store is unavailable.',
  QUEUE_FULL: 'The import queue is full. Try again after a transfer finishes.',
};
const describe = (code) => reasons[code] || (code || 'Request failed').replaceAll('_', ' ');
const byteCount = (bytes) => `${bytes.toLocaleString()} bytes`;

function PageControls({ count, page, setPage }) {
  const pages = Math.ceil(count / 20);
  if (pages <= 1) return null;
  return <div className="oi-controls">
    <button disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
    <span>Page {page + 1} of {pages}</span>
    <button disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>Next</button>
  </div>;
}

function Workspace({ camera }) {
  const [jobs, setJobs] = useState([]);
  const [catalog, setCatalog] = useState(null);
  const [catalogPage, setCatalogPage] = useState(0);
  const [historyPage, setHistoryPage] = useState(0);
  const [revision, setRevision] = useState(0);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [preview, setPreview] = useState(null);
  const current = useRef(null);

  useEffect(() => {
    const controller = new AbortController();
    current.current = controller;
    return () => { controller.abort(); };
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    let timer;
    async function refresh() {
      try {
        const response = await api.history(controller.signal);
        if (controller.signal.aborted) return;
        const selected = response.filter(job => !camera || camera === job.camera);
        setJobs(selected);
        if (selected.some(job => active.includes(job.state) || job.backup === 'PENDING')) {
          timer = setTimeout(refresh, 1200);
        }
      } catch (e) {
        if (!controller.signal.aborted) {
          setError(describe(e.problem?.code));
          timer = setTimeout(refresh, 5000);
        }
      }
    }
    refresh();
    return () => { controller.abort(); clearTimeout(timer); };
  }, [camera, revision]);

  useEffect(() => () => { if (preview) URL.revokeObjectURL(preview.url); }, [preview]);

  async function run(key, operation) {
    const signal = current.current.signal;
    if (busy || signal.aborted) return;
    setBusy(key);
    setError('');
    try {
      await operation(signal);
    } catch (e) {
      if (!signal.aborted && e.name !== 'AbortError') setError(describe(e.problem?.code));
    } finally {
      if (!signal.aborted) setBusy('');
    }
  }

  function browse(cursor) {
    run('browse', async signal => {
      const result = await api.browse(camera, signal, cursor);
      if (!signal.aborted) { setCatalog(result); setCatalogPage(0); }
    });
  }

  function importOne(item) {
    run(item.id, async signal => {
      await api.start(camera, item.id, signal);
      if (!signal.aborted) {
        setCatalog(previous => ({ ...previous, items: previous.items.filter(i => i.id !== item.id) }));
        setCatalogPage(0);
        setRevision(n => n + 1);
      }
    });
  }

  function change(job, action) {
    run(job.id, async signal => {
      await api.change(job.id, action, signal);
      if (!signal.aborted) setRevision(n => n + 1);
    });
  }

  function download(job) {
    run(job.id, async signal => {
      const handle = window.showSaveFilePicker
        ? await window.showSaveFilePicker({ suggestedName: job.name }) : null;
      const response = await api.media(job.id, 'original', signal);
      if (handle) {
        const output = await handle.createWritable();
        await response.body.pipeTo(output, { signal });
      } else {
        const bytes = await response.blob();
        if (signal.aborted) return;
        const url = URL.createObjectURL(bytes);
        const anchor = document.createElement('a');
        anchor.href = url;
        anchor.download = job.name;
        anchor.click();
        setTimeout(() => URL.revokeObjectURL(url), 30000);
      }
    });
  }

  function showPreview(job) {
    run(job.id, async signal => {
      const response = await api.media(job.id, 'preview', signal);
      const blob = await response.blob();
      if (!signal.aborted) setPreview({ name: job.name, url: URL.createObjectURL(blob) });
    });
  }

  return <main className="original-import">
    <Link to="/cameras">Cameras</Link>
    <h1>Original import</h1>
    {camera && <section>
      <h2>Camera card</h2>
      <button onClick={() => browse()} disabled={Boolean(busy)}>{busy === 'browse' ? 'Reading card…' : 'Browse card'}</button>
      {catalog && <>
        {catalog.truncated && <p>The camera catalog reached its scan limit. Only the returned entries are available.</p>}
        {catalog.items.length === 0 && <p>No importable files in this card listing.</p>}
        <ul>{catalog.items.slice(catalogPage * 20, catalogPage * 20 + 20).map(item =>
          <li key={item.id}>
            <span>{item.card} / {item.folder} / <strong>{item.name}</strong>{item.size != null && ` · ${byteCount(item.size)}`}</span>
            <button disabled={Boolean(busy)} onClick={() => importOne(item)} aria-label={`Import ${item.name}`}>Import</button>
          </li>)}</ul>
        <PageControls count={catalog.items.length} page={catalogPage} setPage={setCatalogPage} />
        {catalog.nextCursor && <button disabled={Boolean(busy)} onClick={() => browse(catalog.nextCursor)}>Next camera page</button>}
      </>}
    </section>}
    {error && <p role="alert">{error}</p>}
    <section>
      <h2>Import history</h2>
      {!jobs.length && <p>No imports in this view.</p>}
      <ul>{jobs.slice(historyPage * 20, historyPage * 20 + 20).map(job =>
        <li key={job.id}><div>
          <strong>{job.name}</strong>
          <p>Original: {job.state.toLowerCase()}{job.duplicate && ' · duplicate content'} · Backup: {job.backup.toLowerCase()}</p>
          <p>{byteCount(job.bytes)}{job.total != null && ` / ${byteCount(job.total)}`}</p>
          {active.includes(job.state) && <progress aria-label={`Import progress for ${job.name}`}
            max={job.total || undefined} value={job.total ? job.bytes : undefined} />}
          {job.error && <p>{describe(job.error)}</p>}
          {job.state === 'VERIFIED' && <details><summary>SHA-256</summary><code>{job.sha256}</code></details>}
          <div className="oi-controls">
            {job.state === 'VERIFIED' && <>
              <button disabled={Boolean(busy)} onClick={() => download(job)}>Download original</button>
              {/\.cr3$/i.test(job.name) && <button disabled={Boolean(busy)} onClick={() => showPreview(job)}>Embedded JPEG preview</button>}
              {/\.cr3$/i.test(job.name) && <Link to={`/imports/${encodeURIComponent(job.id)}/raw`}>Inspect RAW frames</Link>}
            </>}
            {job.backup === 'FAILED' && <button disabled={Boolean(busy)} onClick={() => change(job, 'backup-retry')}>Retry backup</button>}
            {['FAILED', 'CANCELLED'].includes(job.state) && job.attempts < 3 &&
              <button disabled={Boolean(busy)} onClick={() => change(job, 'retry')}>Retry import</button>}
            {['QUEUED', 'TRANSFERRING'].includes(job.state) &&
              <button disabled={Boolean(busy)} onClick={() => change(job, 'cancel')}>Cancel import</button>}
          </div>
        </div></li>)}</ul>
      <PageControls count={jobs.length} page={historyPage} setPage={setHistoryPage} />
    </section>
    {preview && <figure><figcaption>{preview.name} · Embedded JPEG preview</figcaption>
      <img src={preview.url} alt={`Embedded preview of ${preview.name}`} />
      <button onClick={() => setPreview(null)}>Close preview</button></figure>}
  </main>;
}

export default function OriginalImport({ cameraId }) {
  const params = useParams();
  const camera = cameraId || params.cameraId || params.id;
  return <Workspace key={camera || 'history'} camera={camera} />;
}
