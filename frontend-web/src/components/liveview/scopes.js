// Display-referred analysis of the decoded preview, never of the rendered guides.
export function analyse(data,width,mode,limit) {
  const bins = Array.from({length:3}, () => new Uint32Array(256));
  const luma = new Uint8Array(data.length/4);
  let highlights = 0, shadows = 0;
  for (let i=0; i<luma.length; i++) {
    const j = 4*i, r = data[j], g = data[j+1], b = data[j+2];
    bins[0][r]++; bins[1][g]++; bins[2][b]++;
    luma[i] = Math.round(.2126*r + .7152*g + .0722*b);
    if (Math.max(r,g,b) >= limit) highlights++;
    if (luma[i] <= 5) shadows++;
  }
  for (let i=0; i<luma.length; i++) {
    const x = i%width, y = Math.floor(i/width), j = 4*i;
    const value = luma[i];
    data[j+3] = 0;
    if (mode === 'Zebra' && Math.max(data[j],data[j+1],data[j+2]) >= limit && (x+y)%10 < 5) {
      data.set([255,48,90,220],j);
    } else if (mode === 'Focus peaking' && x>0 && x<width-1 && y>0 && i+width<luma.length &&
      Math.abs(4*value-luma[i-1]-luma[i+1]-luma[i-width]-luma[i+width]) >= 60) {
      data.set([0,255,158,240],j);
    } else if (mode === 'False colour') {
      const color = value <= 5 ? [80,40,220] : value < 50 ? [0,165,255] :
        value >= limit ? [255,40,40] : value >= 190 ? [255,210,0] : [value,value,value];
      data.set(color,j); data[j+3] = 215;
    }
  }
  return {bins,luma,highlights,shadows};
}
