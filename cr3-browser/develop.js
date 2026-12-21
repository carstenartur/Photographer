import { correct, correctedPairs, geometry, tone } from './optics.js';

// Display approximation fitted jointly on CC0 samples 4696, 5634 and 4654.
// Rows sum to one so this transform preserves a balanced neutral axis.
const displayMatrix = [1.77,-.97,.20, -.24,1.53,-.29, -.04,-.53,1.57];
function hasDisplayProfile(m) {
  return m.toneSupported && (m.cameraModel === 'Canon EOS R5' ||
    m.cameraModel === 'Canon EOS R7' || m.cameraModel === 'Canon EOS-1D X Mark III');
}
let displayCurve, naturalCurve;
export function lookTable(metadata, {look = 'camera'}) {
  let lut;
  if (look === 'natural') {
    naturalCurve ??= Uint16Array.from({length:65536}, (_,i) => Math.round(i*2/(1+i/65535)));
    lut = naturalCurve;
  } else if (hasDisplayProfile(metadata)) {
    displayCurve ??= Uint16Array.from({length:65536}, (_,i) => {
      const x = i/65535;
      return Math.round(65535*(.1*x+.9/(1+Math.exp(-2.215)*((1-x)/x)**1.508)));
    });
    lut = displayCurve;
  } else return null;
  return lut;
}

function applyLook(data, metadata, options) {
  const lut = lookTable(metadata, options);
  if (!lut) return tone(data);
  for (let i=0; i<data.length; ++i) data[i] = lut[data[i]];
}

const patterns = ['RGGB', 'GRBG', 'GBRG', 'BGGR'];
const clip = x => Math.max(0, Math.min(65535, x + 0.5));

// Bilinear interpolation in sensor space. Reflect the outermost neighbors so
// the CFA phase is preserved even at corners. Output is linear RGB, interleaved.
function calibration(raw, { exposure = 0, black = raw.black, white = raw.white,
  gains = raw.gains, look = 'camera', cameraTone = true,
  matrix = look === 'camera' && cameraTone && hasDisplayProfile(raw) ? displayMatrix : raw.matrix } = {}, requireData = true) {
  if (!['camera','natural','linear'].includes(look)) throw RangeError('Invalid look');
  const { data, ...metadata } = raw;
  const { width: w, height: h, pattern } = metadata;
  if (!Number.isInteger(w) || !Number.isInteger(h) || w < 1 || h < 1 ||
      (requireData && !(data instanceof Uint16Array)) ||  !(patterns.includes(pattern) || pattern==='RGB') ||
      !(white > black) || black < 0 || white > 65535 || Math.abs(exposure) > 16 ||
      gains.length !== 3 || matrix.length !== 9 ||
      ![black, white, exposure, ...gains, ...matrix].every(Number.isFinite)) {
    throw RangeError('Invalid Bayer image or calibration');
  }

  const scale = 65535 * 2 ** exposure / (white - black);
  return { m: matrix.map((v, i) => v * gains[i % 3] * scale), black, metadata };
}

export function settings(w, h, metadata, options) {
  const { optics = true, cameraTone = true, shading = 1, crop = true } = options;
  if (!Number.isFinite(shading) || shading < 0 || shading > 1) throw RangeError('Invalid shading');
  const corrected = Boolean(crop && optics && metadata.profile && w >= 2 && h >= 2);
  if (corrected) {
    if (metadata.profile.length !== 9 || !metadata.profile.every(Number.isFinite))
      throw RangeError('Invalid optical profile');
  }
  const toned = Boolean(cameraTone && options.look !== 'linear' &&
    (options.look === 'natural' || metadata.toneSupported));
  return {corrected, toned, shading};
}

function finish(rgb, w, h, metadata, options) {
  const {corrected, toned, shading} = settings(w, h, metadata, options);
  if (corrected) correct(rgb, w, h, metadata.profile, shading);
  if (toned) applyLook(rgb, metadata, options);
  return { width: w, height: h, data: rgb, bitDepth: 16, metadata, corrected, toned };
}

export function developCells(raw, w, h, options = {}) {
  const { m, black, metadata } = calibration(raw, options);
  const { data, pattern, activeArea: [left, top] } = raw;
  const phase = (left & 1) + 2*(top & 1);
  const ri = pattern.indexOf('R') ^ phase, bi = 3-ri;
  const g1 = ri ^ 1, g2 = ri ^ 2;
  const rgb = new Uint16Array(3*w*h);
  for (let i = 0, j = 0; i < data.length; i+=4, j+=3) {
    const r = Math.max(0, data[i+ri]-black);
    const g = Math.max(0, (data[i+g1]+data[i+g2])*0.5-black);
    const b = Math.max(0, data[i+bi]-black);
    rgb[j] = clip(m[0]*r + m[1]*g + m[2]*b);
    rgb[j+1] = clip(m[3]*r + m[4]*g + m[5]*b);
    rgb[j+2] = clip(m[6]*r + m[7]*g + m[8]*b);
  }
  return finish(rgb, w, h, metadata, options);
}

function bayerSegment(data,left,top,w,pattern,redSite,m,black) {
  return function render(y,rgb,j,base,up,down,from,to) {
    const phase = 2 * ((y+top) & 1);
    for (let x = from, i = base+left+from; x < to; x++, i++, j+=3) {
      const l = x === 0 ? i + 1 : i - 1;
      const r = x === w - 1 ? i - 1 : i + 1;
      const site = phase + ((x+left) & 1);
      const horizontal = (data[l] + data[r]) / 2;
      const vertical = (data[i + up] + data[i + down]) / 2;
      let red, green, blue;
      if ((site ^ redSite) === 1 || (site ^ redSite) === 2) {
        green = data[i];
        const redRow = (site ^ 1) === redSite;
        red = redRow ? horizontal : vertical;
        blue = redRow ? vertical : horizontal;
      } else {
        const diagonal = (data[l + up] + data[r + up] + data[l + down] + data[r + down]) / 4;
        green = (horizontal + vertical) / 2;
        red = site === redSite ? data[i] : diagonal;
        blue = pattern[site] === 'B' ? data[i] : diagonal;
      }
      red = Math.max(0, red - black);
      green = Math.max(0, green - black);
      blue = Math.max(0, blue - black);
      rgb[j] = clip(m[0]*red + m[1]*green + m[2]*blue);
      rgb[j+1] = clip(m[3]*red + m[4]*green + m[5]*blue);
      rgb[j+2] = clip(m[6]*red + m[7]*green + m[8]*blue);
    }
  }
}

// Canon stores narrow vertical slices. Keep two boundary columns across slices
// and wait for the next row before interpolating each horizontal segment.
export function canonRows(meta, options, consume) {
  const {width:stride,height,pattern}=meta;
  const [left,top,w,h]=options.crop===false?[0,0,stride,height]:meta.activeArea;
  const data=new Uint16Array(3*stride), seam=new Uint16Array(2*h);
  const {m,black,metadata}=calibration({...meta,data},options);
  const {corrected,toned}=settings(w,h,meta,options);
  const render=bayerSegment(data,left,top,w,pattern,pattern.indexOf('R'),m,black);
  const rgb=new Uint16Array(3*w*(consume?1:h));
  function emit(y,from,to) {
    const base=y%3*stride;
    const up=(y===0?1:(y-1)%3)*stride-base;
    const down=(y===h-1?(y-1)%3:(y+1)%3)*stride-base;
    const j=consume?0:3*(y*w+from);
    render(y,rgb,j,base,up,down,from,to);
    if(toned || consume) {
      const segment=rgb.subarray(j,j+3*(to-from));
      if(toned) applyLook(segment,metadata,options);
      if(consume && consume({x:from,y,width:to-from,data:segment})?.then)
        throw TypeError('CR2 segment consumers must be synchronous');
    }
  }
  function collect(row,v,start,n) {
    const y=v-top,lo=Math.max(left,start),hi=Math.min(left+w,start+n);
    if(y<0 || y>=h || lo>=hi) return;
    const base=y%3*stride;
    if(lo>left) data[base+lo-1]=seam[2*y+1];
    if(lo>left+1) data[base+lo-2]=seam[2*y];
    data.set(row.subarray(lo,hi),base+lo);
    if(hi>left+1) seam[2*y]=data[base+hi-2];
    seam[2*y+1]=data[base+hi-1];
    const from=Math.max(0,lo-left-1),to=hi-left===w?w:hi-left-1;
    if(from>=to || !y) return;
    emit(y-1,from,to);
    if(y===h-1) emit(y,from,to);
  }
  const result={width:w,height:h,bitDepth:16,metadata,corrected,toned};
  if(!consume) result.data=rgb;
  return {collect,result};
}

export function sensorLayout(raw, options) {
  const { m, black, metadata } = calibration(raw, options, false);
  const { width: stride, height, pattern } = raw;
  const [left,top,w,h] = options.crop === false || !raw.activeArea
    ? [0,0,stride,height] : raw.activeArea;
  const linear = pattern==='RGB';
  const min = linear ? 1 : 2;
  if (![left,top,w,h].every(Number.isInteger) ||
      left < 0 || top < 0 || w < min || h < min || left+w > stride || top+h > height)
    throw RangeError('Invalid sensor area');
  return {w,h,left,top,m,black,metadata,redSite:pattern.indexOf('R')};
}

export function sensorRows(raw, options) {
  const {w,h,left,top,m,black,metadata,redSite} = sensorLayout(raw,options);
  const {data,width:stride,height,pattern} = raw;
  const linear = pattern==='RGB';
  if (!(data instanceof Uint16Array) || data.length !== stride*height*(linear?3:1)) throw RangeError('Invalid sensor area');
  if (linear) return {w,h,metadata,demosaic(y,rgb,j) {
    for(let x=0,i=3*((y+top)*stride+left);x<w;x++,i+=3,j+=3) {
      const r=Math.max(0,data[i]-black),g=Math.max(0,data[i+1]-black),b=Math.max(0,data[i+2]-black);
      rgb[j]=clip(m[0]*r+m[1]*g+m[2]*b);
      rgb[j+1]=clip(m[3]*r+m[4]*g+m[5]*b);
      rgb[j+2]=clip(m[6]*r+m[7]*g+m[8]*b);
    }
  }};
  const render = bayerSegment(data,left,top,w,pattern,redSite,m,black);
  function demosaic(y, rgb, j) {
    const up = y === 0 ? stride : -stride;
    const down = y === h - 1 ? -stride : stride;
    render(y,rgb,j,(y+top)*stride,up,down,0,w);
  }
  return {w, h, metadata, demosaic, left, top, m, black, redSite};
}

export function developRaw(raw, options = {}) {
  const {w, h, metadata, demosaic} = sensorRows(raw, options);
  const rgb = new Uint16Array(3*w*h);
  const {corrected, toned} = settings(w,h,metadata,options);
  for (let y = 0; y < h; y++) {
    demosaic(y, rgb, y*3*w);
    if (!corrected && toned) applyLook(rgb.subarray(y*3*w,(y+1)*3*w),metadata,options);
  }
  if (corrected) return finish(rgb,w,h,metadata,options);
  return {width:w, height:h, data:rgb, bitDepth:16, metadata, corrected, toned};
}

// Deliver alternating upper and lower strips in display coordinates. Await
// each consumer before reusing storage, including across worker transfers.
export async function developStrips(raw, consume, options = {}) {
  const {w, h, metadata, demosaic} = sensorRows(raw, options);
  const {corrected, toned, shading} = settings(w, h, metadata, options);
  const info = {width:w, height:h, bitDepth:16, metadata, corrected, toned};
  const remap = corrected && correctedPairs(w, h, metadata.profile, shading, demosaic);
  const rows = Math.min(64, Math.ceil(h/2));
  const stride = 3*w;
  let pair = new Uint16Array(2*rows*stride);
  for (let y = 0; y < h-y; y += rows) {
    const count = Math.min(rows, Math.ceil(h/2)-y);
    const lower = Math.min(count, Math.floor(h/2)-y);
    const length = (count+lower)*stride;
    for (let dy = 0; dy < count; dy++) {
      const top = dy*stride, bottom = length-stride-top;
      if (remap) remap(y+dy, pair, top, bottom);
      else {
        demosaic(y+dy, pair, top);
        if (top !== bottom) demosaic(h-1-y-dy, pair, bottom);
      }
    }
    if (toned) applyLook(pair.subarray(0,length), metadata, options);
    // The worker gets its transferred buffer back from the consumer.
    pair = await consume({pair, y, count, lower, width:w, height:h});
  }
  return info;
}

let srgb, srgb16;
export function srgb16Table() {
  return srgb16 ??= Uint16Array.from({length:65536}, (_,i) => {
    const v = i/65535;
    return Math.round(65535*(v <= .0031308 ? 12.92*v : 1.055*v**(1/2.4)-.055));
  });
}

export function checkTransfer(transfer) {
  if (transfer !== undefined && transfer !== 'linear' && transfer !== 'srgb')
    throw RangeError('Expected linear or srgb transfer');
}

function srgbTable() {
  return srgb ??= Uint8ClampedArray.from({length:65536}, (_, i) => {
    const v = i / 65535;
    return 255 * (v <= 0.0031308 ? 12.92*v : 1.055*v**(1/2.4)-0.055);
  });
}

export function renderPreview({ width, height, data, transfer }, maxEdge = 1600) {
  if (!Number.isInteger(maxEdge) || maxEdge < 1 || data.length !== width * height * 3)
    throw RangeError('Invalid preview dimensions');
  const step = Math.max(1, Math.ceil(Math.max(width, height) / maxEdge));
  const result = new ImageData(Math.ceil(width / step), Math.ceil(height / step));
  const lut = transfer === 'srgb' ? null : srgbTable();
  let j = 0;
  for (let y = 0; y < height; y += step) {
    for (let x = 0; x < width; x += step) {
      for (let c = 0; c < 3; c++) {
        const code = data[3*(y*width+x)+c];
        result.data[j++] = lut ? lut[code] : code/257;
      }
      result.data[j++] = 255;
    }
  }
  return result;
}

// Keep one reusable display buffer, including for the short center strips.
export function canvasWriter(canvas) {
  let scratch, context;
  const table = srgbTable();
  return ({data, width, height, imageHeight, y}) => {
    if (!scratch) {
      canvas.width = width;
      canvas.height = imageHeight;
      context = canvas.getContext('2d', {willReadFrequently:true});
      if (!context) throw Error('Canvas unavailable');
      scratch = new ImageData(width, height);
    }
    const pixels = scratch.data;
    for (let i=0, j=0; i<data.length; i+=3, j+=4) {
      pixels[j] = table[data[i]];
      pixels[j+1] = table[data[i+1]];
      pixels[j+2] = table[data[i+2]];
      pixels[j+3] = 255;
    }
    context.putImageData(scratch, 0, y, 0, 0, width, height);
  };
}

// A CRX cursor returns complete sensor rows from every horizontal tile. Keep
// three Bayer rows and the vertical support of the lens transform. The
// mirrored lookup must use the upper row's coordinates for both halves.
export async function developForward(meta, read, options = {}, consume, batch = 64) {
  if(!Number.isInteger(batch) || batch<1 || batch>256) throw RangeError('Expected 1..256 CRX rows');
  const {width:stride,height,pattern}=meta;
  const [left,top,w,h]=options.crop===false?[0,0,stride,height]:meta.activeArea;
  if(w<2 || h<2 || left<0 || top<0 || left+w>stride || top+h>height)
    throw RangeError('Invalid CRX crop');
  const data=new Uint16Array(3*stride);
  const {m,black,metadata}=calibration({...meta,data},options);
  const render=bayerSegment(data,left,top,w,pattern,pattern.indexOf('R'),m,black);
  const {corrected,toned,shading}=settings(w,h,meta,options);
  const info={width:w,height:h,bitDepth:16,metadata,corrected,toned};
  const pitch=3*w;
  let pair=new Uint16Array(pitch*(consume?Math.min(batch,h):h));
  const grid=corrected && geometry(w,h,meta.profile,shading,true);
  const cache=grid && Array.from({length:3},()=>new Float32Array(grid.capacity));
  const line=grid && new Uint16Array(pitch);
  let input=0, source=0, band, offset=0;
  function unpack() {
    if(!band || offset===band.length) {
      const n=Math.min(batch,height-input);
      band=read(n);
      if(!band || band.length!==stride*n) throw Error('Short CRX band');
      offset=0;
    }
    const y=input++-top;
    if(y>=0 && y<h) data.set(band.subarray(offset,offset+stride),(y%3)*stride);
    offset+=stride;
  }
  function demosaic(y,output,start) {
    while(input<=top+Math.min(y+1,h-1)) unpack();
    const base=(y%3)*stride;
    const up=((y===0?1:y-1)%3)*stride-base;
    const down=((y===h-1?h-2:y+1)%3)*stride-base;
    render(y,output,start,base,up,down,0,w);
  }
  for(let y=0;y<h;y+=batch) {
    const count=Math.min(batch,h-y);
    const start=consume?0:pitch*y;
    for(let i=y;i<y+count;i++) {
      const dest=start+(i-y)*pitch;
      if(!grid) {
        demosaic(i,pair,dest);
        continue;
      }
      while(source<Math.min(h,i+grid.reach+1)) {
        demosaic(source,line,0);
        const mirror=h-1-source;
        for(let c=0;c<3;c++)
          grid.fill(cache[c],Math.min(source,mirror),line,source<=mirror?c:-1,source>mirror?c:-1);
        source++;
      }
      const mirror=h-1-i;
      for(let c=0;c<3;c++)
        grid.write(cache[c],Math.min(i,mirror),c,pair,i<mirror?dest+c:-1,i>=mirror?dest+c:-1);
    }
    if(y+count===h) while(input<height) unpack();
    if(toned) applyLook(pair.subarray(start,start+count*pitch),metadata,options);
    if(consume) pair=await consume({pair,y,count,lower:0,width:w,height:h});
  }
  if(!consume) info.data=pair;
  return info;
}
