// Normalized RAW -> embedded JPEG coordinates, keyed by immutable gallery
// sample ID. The shared viewport is the intersection of both RAW stages and JPEG.
const fits = {
  3496: [[0.996004, 0.994609, 0.001572, 0.00209], [0.996246, 0.994937, 0.001558, 0.002054]],
  3506: [[1.005337, 1.006651, -0.002769, -0.004111], [1.005194, 1.00681, -0.002731, -0.004293]],
  4654: [[1.004446, 1.004443, -0.002352, -0.003481], [1.004451, 1.004443, -0.002419, -0.003578]],
  4696: [[0.975142, 0.971852, -0.003456, -0.003808], [0.975152, 0.971917, -0.003526, -0.003963]],
  5634: [[0.979645, 0.985759, -0.002195, -0.003263], [0.980165, 0.985365, -0.00215, -0.003243]],
};

export function comparison(id, stage) {
  const pair = fits[id];
  if (!pair) return '';
  const [a,b] = pair;
  const [sx,sy,x,y] = stage === 'raw' ? a : stage === 'full' ? b : [1,1,0,0];
  const left = Math.max(0,a[2],b[2]), top = Math.max(0,a[3],b[3]);
  const w = Math.min(1,a[0]+a[2],b[0]+b[2])-left;
  const h = Math.min(1,a[1]+a[3],b[1]+b[3])-top;
  return `translate(${100*(x-left)/w}%,${100*(y-top)/h}%) scale(${sx/w},${sy/h})`;
}
