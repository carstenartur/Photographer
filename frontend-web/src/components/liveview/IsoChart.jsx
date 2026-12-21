import { analyseIso } from './isoAnalysis';

const channels = ['R','Gr','Gb','B'];
const colors = ['#d04545','#178449','#7f9836','#3475d2'];

export default function IsoChart({rows}) {
  if (!rows.length) return null;
  const samples = [...rows].sort((a,b) => a.iso-b.iso);
  const x = value => 52 + 486 * Math.log2(value/samples[0].iso) /
    Math.max(.01,Math.log2(samples.at(-1).iso/samples[0].iso));
  const values = samples.flatMap(r => r.metrics.range);
  const low = Math.floor(Math.min(...values)), high = Math.ceil(Math.max(...values))+1;
  const y = value => 165 - 144*(value-low)/(high-low);
  const findings = analyseIso(samples);
  return <section className="iso-chart">
    <h3>Measured dynamic range · EV</h3>
    <svg viewBox="0 0 580 206" role="img" aria-label="Dynamic range per Bayer channel by ISO">
      {[low,(low+high)/2,high].map(v => <g key={v}>
        <text x="44" y={y(v)+4} textAnchor="end">{v}</text>
        <line x1="52" x2="538" y1={y(v)} y2={y(v)} stroke="currentColor" opacity=".22"/>
      </g>)}
      {channels.map((c,i) => <g key={c} stroke={colors[i]} fill={colors[i]}>
        <polyline fill="none" strokeWidth="2" points={samples.map(r => x(r.iso)+','+y(r.metrics.range[i])).join(' ')}/>
        {samples.map(r => <circle key={r.iso} cx={x(r.iso)} cy={y(r.metrics.range[i])} r="3">
          <title>{c} · ISO {r.iso} · {r.metrics.range[i].toFixed(2)} EV</title></circle>)}
      </g>)}
      {samples.map((r,i) => i % Math.ceil(samples.length/6) === 0 &&
        <text key={r.iso} x={x(r.iso)} y="189" textAnchor="middle">{r.iso}</text>)}
    </svg>
    <div>{channels.map((c,i) => <span key={c} style={{color:colors[i]}}>● {c} </span>)} · ISO (log scale)</div>
    <p>{findings.length ? findings.join(' · ') : 'No supported ISO transition detected.'}</p>
    <small>Estimated input noise requires a validated shot-noise fit in all four channels. Candidates depend on RAW processing and lighting.</small>
    <table><thead><tr><th>ISO</th>{channels.map(c => <th key={c}>{c} EV</th>)}<th>Noise ≈ e⁻ (median)</th></tr></thead>
      <tbody>{samples.map(r => {
        const sorted = r.metrics.inputNoise?.toSorted((a,b) => a-b);
        return <tr key={r.iso}><td>{r.iso}</td>{r.metrics.range.map((v,i) => <td key={channels[i]}>{v.toFixed(2)}</td>)}
          <td>{sorted ? ((sorted[1]+sorted[2])/2).toFixed(2) : '—'}</td></tr>;
      })}</tbody></table>
  </section>;
}
