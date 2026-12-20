const patterns = ['RGGB', 'GRBG', 'GBRG', 'BGGR'];
const clip = x => Math.max(0, Math.min(65535, Math.round(x)));

// Bilinear interpolation in sensor space. Reflect the outermost neighbors so
// the CFA phase is preserved even at corners. Output is linear RGB, interleaved.
export function developRaw(raw, { exposure = 0, black = raw.black, white = raw.white,
  gains = raw.gains, matrix = raw.matrix } = {}) {
  const { data, ...metadata } = raw;
  const { width: w, height: h, pattern } = metadata;
  if (!Number.isInteger(w) || !Number.isInteger(h) || w < 2 || h < 2 ||
      !(data instanceof Uint16Array) || data.length !== w * h || !patterns.includes(pattern) ||
      !(white > black) || black < 0 || white > 65535 || Math.abs(exposure) > 16 ||
      gains.length !== 3 || matrix.length !== 9 ||
      ![black, white, exposure, ...gains, ...matrix].every(Number.isFinite)) {
    throw RangeError('Invalid Bayer image or calibration');
  }
  const rgb = new Uint16Array(3 * data.length);
  const scale = 65535 * 2 ** exposure / (white - black);
  const m = matrix.map((v, i) => v * gains[i % 3] * scale);
  for (let y = 0; y < h; y++) {
    const up = y === 0 ? w : -w;
    const down = y === h - 1 ? -w : w;
    const phase = 2 * (y & 1);
    for (let x = 0, i = y * w; x < w; x++, i++) {
      const l = x === 0 ? i + 1 : i - 1;
      const r = x === w - 1 ? i - 1 : i + 1;
      const site = phase + (x & 1);
      const horizontal = (data[l] + data[r]) / 2;
      const vertical = (data[i + up] + data[i + down]) / 2;
      let red, green, blue;
      if (pattern[site] === 'G') {
        green = data[i];
        const redRow = pattern[site ^ 1] === 'R';
        red = redRow ? horizontal : vertical;
        blue = redRow ? vertical : horizontal;
      } else {
        const diagonal = (data[l + up] + data[r + up] + data[l + down] + data[r + down]) / 4;
        green = (horizontal + vertical) / 2;
        red = pattern[site] === 'R' ? data[i] : diagonal;
        blue = pattern[site] === 'B' ? data[i] : diagonal;
      }
      red = Math.max(0, red - black);
      green = Math.max(0, green - black);
      blue = Math.max(0, blue - black);
      rgb[3*i] = clip(m[0]*red + m[1]*green + m[2]*blue);
      rgb[3*i+1] = clip(m[3]*red + m[4]*green + m[5]*blue);
      rgb[3*i+2] = clip(m[6]*red + m[7]*green + m[8]*blue);
    }
  }
  return { width: w, height: h, data: rgb, bitDepth: 16, metadata };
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
