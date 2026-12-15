import { useEffect, useRef, useState } from 'react';
import FramePreview from './FramePreview';

function subdivide({ columns, rows }, tiles) {
  const stride = 2 * columns;
  const cells = tiles.flatMap((tile) => {
    const first = 2 * Math.floor(tile / columns) * stride + 2 * (tile % columns);
    return [first, first + 1, first + stride, first + stride + 1];
  });
  return [stride, 2 * rows, ...cells.sort((a, b) => a - b)];
}

export default function FocusAreaPicker({ job, busy, onMerge, onClose }) {
  const [tiles, setTiles] = useState([]);
  const [grid, setGrid] = useState(null);
  const [fine, setFine] = useState(false);
  const limit = fine ? 8 : 32;
  const [cursor, setCursor] = useState(0);
  const section = useRef(null);

  useEffect(() => {
    section.current?.scrollIntoView?.({ block: 'nearest' });
  }, []);

  function fitGrid({ currentTarget: { naturalWidth: width, naturalHeight: height } }) {
    // Keep cells nearly square on both portrait and landscape captures.
    const short = Math.min(width, height);
    const count = Math.min(10, Math.floor(short / 8));
    if (!count) return;
    const axis = (length) => Math.min(20, Math.floor(length / 8), Math.round(length * count / short));
    const columns = axis(width);
    const rows = axis(height);
    setGrid({ columns, rows, canSplit: width >= 16 * columns && height >= 16 * rows });
  }

  function move(event, tile) {
    const { columns, rows } = grid;
    const step = { ArrowRight: 1, ArrowLeft: -1, ArrowDown: columns, ArrowUp: -columns }[event.key];
    if (!step) return;
    event.preventDefault();
    const next = tile + step;
    if (next >= 0 && next < columns * rows) event.currentTarget.parentElement.children[next].focus();
  }

  function toggle(tile) {
    setTiles((current) => current.includes(tile)
      ? current.filter((value) => value !== tile)
      : current.length === limit ? current : [...current, tile].sort((a, b) => a - b));
  }

  return (
    <section ref={section} className="form-card focus-picker" aria-label="Focus areas">
      <h2>Choose focus areas · {job.id.substring(0, 8)}</h2>
      <p>Mark important details on the first frame. Use a pointer or the arrow keys and Space. Use a stationary stack with matching framing.
        Selection checks these areas before alignment. Other details may be lost.</p>
      <div className="focus-canvas">
        <FramePreview jobId={job.id} frameId={job.frames[0]} alt="First frame for focus areas"
          onLoad={fitGrid} />
        {grid && <div className="focus-grid" style={{ gridTemplateColumns: `repeat(${grid.columns}, 1fr)` }}>
          {Array.from({ length: grid.columns * grid.rows }, (_, tile) => (
            <button type="button" key={tile}
              aria-label={`Row ${Math.floor(tile / grid.columns) + 1}, column ${tile % grid.columns + 1}`}
              aria-pressed={tiles.includes(tile)}
              tabIndex={cursor === tile ? 0 : -1} onFocus={() => setCursor(tile)}
              onKeyDown={(event) => move(event, tile)} disabled={busy}
              aria-disabled={tiles.length >= limit && !tiles.includes(tile)}
              onClick={() => toggle(tile)}>
              {tiles.includes(tile) && '✓'}
            </button>
          ))}
        </div>}
      </div>
      {grid?.canSplit && (
        <label className="focus-split">
          <input type="checkbox" checked={fine} disabled={busy || tiles.length > 8}
            onChange={(event) => setFine(event.target.checked)} />
          Check four parts per area for fine detail (up to 8 areas)
        </label>
      )}
      <p role="status">{tiles.length} of {limit} areas marked. All frames are read.
        If the focus peaks are unclear, the full stack is used.</p>
      <div className="card-actions">
        <button className="btn btn-primary" disabled={busy || tiles.length === 0}
          onClick={() => onMerge(job, fine ? subdivide(grid, tiles) : [grid.columns, grid.rows, ...tiles])}>Merge using marked areas</button>
        <button className="btn" disabled={busy || tiles.length === 0} onClick={() => setTiles([])}>Clear areas</button>
        <button className="btn" disabled={busy} onClick={onClose}>Close areas</button>
      </div>
    </section>
  );
}
