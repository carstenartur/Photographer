import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
const [, , module, mode, path] = process.argv;
const { decodeRaw, decodeCR3, decodePreview, renderPreview } = await import(pathToFileURL(module));
const start = performance.now();
const file = readFileSync(path);
const input = file.byteOffset === 0 && file.byteLength === file.buffer.byteLength
  ? file.buffer : file.buffer.slice(file.byteOffset, file.byteOffset + file.byteLength);
let image;
if (mode === 'raw') image = await decodeRaw(input);
else if (mode === 'rgb') image = await decodeCR3(input);
else if (mode === 'neutral') image = await decodeCR3(input, { optics: false, cameraTone: false, crop: false });
else if (mode === 'preview') {
  if (decodePreview) image = await decodePreview(input);
  else {
    globalThis.ImageData = class {
      constructor(width, height) {
        this.width = width;
        this.height = height;
        this.data = new Uint8ClampedArray(width * height * 4);
      }
    };
    image = renderPreview(await decodeCR3(input));
  }
} else throw Error('Invalid mode');
console.log(module, mode, image.width + 'x' + image.height,
  (performance.now() - start).toFixed(1), (process.resourceUsage().maxRSS / 1024).toFixed(1));
