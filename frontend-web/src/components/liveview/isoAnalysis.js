// Heuristics require agreement across all four Bayer sites. Never bridge missing fits.
export function analyseIso(rows) {
  const hints = [];
  let start = 0;
  function plateau(end) {
    if (end-start >= 2 && rows[end].iso >= 2*rows[start].iso) {
      hints.push('Near-invariant read noise · ISO ' + rows[start].iso + '–' + rows[end].iso);
    }
  }
  for (let i=1;i<rows.length;i++) {
    const prev = rows[i-1], row = rows[i];
    const a = prev.metrics.inputNoise, b = row.metrics.inputNoise;
    if (!a || !b || row.iso > 2.1*prev.iso) {
      plateau(i-1);
      start=i;
      continue;
    }
    if (b.every((v,k) => v <= .75*a[k])) {
      hints.push('Possible gain switch · ISO ' + prev.iso + ' → ' + row.iso);
    }
    if (!b.every((v,k) => {
      const values = rows.slice(start,i+1).map(r => r.metrics.inputNoise[k]);
      return Math.max(...values) <= 1.10*Math.min(...values);
    })) {
      plateau(i-1);
      start=i;
    }
  }
  if (rows.length) plateau(rows.length-1);
  return hints;
}
