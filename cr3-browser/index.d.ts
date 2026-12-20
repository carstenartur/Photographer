export interface Metadata {
  width: number;
  height: number;
  bitDepth: number;
  pattern: 'RGGB' | 'GRBG' | 'GBRG' | 'BGGR';
  frames: number;
  cameraModel: string | null;
  iso: number;
  orientation: number;
  black: number;
  white: number;
  gains: number[];
  matrix: number[];
  activeArea: [number, number, number, number];
  lensModel: string | null;
  focalLengthMm: number;
  pictureStyle: number;
  toneSupported: boolean;
  /** PTLens a/b/c, red/blue scales, PA k1/k2/k3 and crop factor. */
  profile: number[] | null;
}
export interface RawImage extends Metadata {
  data: Uint16Array;
}
export interface RGB16 {
  width: number;
  height: number;
  bitDepth: 16;
  data: Uint16Array;
  metadata: Metadata;
  corrected: boolean;
  toned: boolean;
}
export interface Development {
  /** Use the active area. Setting false disables calibrated optics. */
  crop?: boolean;
  optics?: boolean;
  look?: 'camera' | 'natural' | 'linear';
  cameraTone?: boolean;
  /** Vignetting correction strength from 0 to 1. */
  shading?: number;
  /** Exposure compensation in stops, from -16 to 16. */
  exposure?: number;
  black?: number;
  white?: number;
  /** Three channel multipliers in RGB order. */
  gains?: number[];
  /** Row-major 3 by 3 color matrix. */
  matrix?: number[];
}
export function readMetadata(file: ArrayBuffer | Blob): Promise<Metadata>;
export function extractPreview(file: ArrayBuffer | Blob): Promise<Uint8Array>;
export function decodeRaw(file: ArrayBuffer | Blob): Promise<RawImage>;
export function decodeCR3(file: ArrayBuffer | Blob, options?: Development): Promise<RGB16>;
export function developRaw(raw: RawImage, options?: Development): RGB16;
export function renderPreview(image: RGB16, maxEdge?: number): ImageData;
export function decodePreview(file: ArrayBuffer | Blob,
  options?: Omit<Development, 'crop'> & { maxEdge?: number }): Promise<RGB16>;

export interface RGB16Strip {
  width: number;
  height: number;
  y: number;
  imageHeight: number;
  /** Borrowed until the callback settles. Copy with slice() to retain. */
  data: Uint16Array;
}
/** Full RGB16 in alternating top and bottom strips, each in increasing row order. */
export function decodeStrips(file: ArrayBuffer | Blob,
  onStrip: (strip: RGB16Strip) => void | Promise<void>,
  options?: Development & { signal?: AbortSignal }): Promise<Omit<RGB16, 'data'>>;
export function canvasWriter(canvas: HTMLCanvasElement | OffscreenCanvas): (strip: RGB16Strip) => void;
