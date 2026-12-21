import type {FullCR3Options, RGB16} from './index.js';

/** Read a local CR3 into shared worker scratch. The destination must match the developed dimensions. */
export function decodeCR3File(path: string | URL, options?: FullCR3Options & {
  destination?: Uint16Array;
  workers?: 2 | 4;
}): Promise<RGB16>;
