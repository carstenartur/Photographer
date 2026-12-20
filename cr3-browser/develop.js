import { correct, tone } from './optics.js';

const patterns = ['RGGB', 'GRBG', 'GBRG', 'BGGR'];
const clip = x => Math.max(0, Math.min(65535, x + 0.5));

// Bilinear interpolation in sensor space. Reflect the outermost neighbors so
// the CFA phase is preserved even at corners. Output is linear RGB, interleaved.
function calibration(raw, { exposure = 0, black = raw.black, white = raw.white,
  gains = raw.gains, matrix = raw.matrix } = {}) {
  const { data, ...metadata } = raw;
  const { width: w, height: h, pattern } = metadata;
  if (!Number.isInteger(w) || !Number.isInteger(h) || w < 2 || h < 2 ||
      !(data instanceof Uint16Array) ||  !patterns.includes(pattern) ||
      !(white > black) || black < 0 || white > 65535 || Math.abs(exposure) > 16 ||
      gains.length !== 3 || matrix.length !== 9 ||
      ![black, white, exposure, ...gains, ...matrix].every(Number.isFinite)) {
    throw RangeError('Invalid Bayer image or calibration');
  }

  const scale = 65535 * 2 ** exposure / (white - black);
  return { m: matrix.map((v, i) => v * gains[i % 3] * scale), black, metadata };
}

function finish(rgb, w, h, metadata, options) {
  const { optics = true, cameraTone = true, shading = 1, crop = true } = options;
  if (!Number.isFinite(shading) || shading < 0 || shading > 1) throw RangeError('Invalid shading');
  const corrected = Boolean(crop && optics && metadata.profile && w >= 2 && h >= 2);
  if (corrected) {
    if (metadata.profile.length !== 9 || !metadata.profile.every(Number.isFinite))
      throw RangeError('Invalid optical profile');
    correct(rgb, w, h, metadata.profile, shading);
  }
  const toned = Boolean(cameraTone && metadata.toneSupported);
  if (toned) tone(rgb);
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

export function developRaw(raw, options = {}) {
  const { m, black, metadata } = calibration(raw, options);
  const { data, width: stride, height, pattern } = raw;
  const [left,top,w,h] = options.crop === false || !raw.activeArea
    ? [0,0,stride,height] : raw.activeArea;
  if (data.length !== stride*height || ![left,top,w,h].every(Number.isInteger) ||
      left < 0 || top < 0 || w < 2 || h < 2 || left+w > stride || top+h > height)
    throw RangeError('Invalid sensor area');
  const rgb = new Uint16Array(3*w*h);
  const redSite = pattern.indexOf('R');
  let j = 0;
  for (let y = 0; y < h; y++) {
    const up = y === 0 ? stride : -stride;
    const down = y === h - 1 ? -stride : stride;
    const phase = 2 * ((y+top) & 1);
    for (let x = 0, i = (y+top)*stride+left; x < w; x++, i++, j+=3) {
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
  return finish(rgb, w, h, metadata, options);
}

export function renderPreview({ width, height, data }, maxEdge = 1600) {
  if (!Number.isInteger(maxEdge) || maxEdge < 1 || data.length !== width * height * 3)
    throw RangeError('Invalid preview dimensions');
  const step = Math.max(1, Math.ceil(Math.max(width, height) / maxEdge));
  const result = new ImageData(Math.ceil(width / step), Math.ceil(height / step));
  let j = 0;
  for (let y = 0; y < height; y += step) {
    for (let x = 0; x < width; x += step) {
      for (let c = 0; c < 3; c++) {
        const v = data[3*(y*width+x)+c] / 65535;
        result.data[j++] = 255 * (v <= 0.0031308 ? 12.92*v : 1.055*v**(1/2.4)-0.055);
      }
      result.data[j++] = 255;
    }
  }
  return result;
}
