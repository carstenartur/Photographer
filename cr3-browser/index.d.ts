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
  /** Absent for the original linear-light output. */
  transfer?: 'srgb';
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
export interface FullCR3Options extends Development, Parallelism {
  /** Apply the sRGB transfer after optical correction and tone. Defaults to linear. */
  transfer?: 'linear' | 'srgb';
}
export interface Parallelism { workers?: 1 | 2 | 4 }
export function decodeRaw(file: ArrayBuffer | Blob, options?: Parallelism): Promise<RawImage>;
export function decodeCR3(file: ArrayBuffer | Blob, options?: FullCR3Options): Promise<RGB16>;
/** Reuse exactly width * height * 3 samples. A failed import can leave partial output. */
export function decodeCR3Into(file: ArrayBuffer | Blob, destination: Uint16Array,
  options?: FullCR3Options): Promise<RGB16>;
export function developRaw(raw: RawImage, options?: Development): RGB16;
export function renderPreview(image: RGB16 | DNGImage, maxEdge?: number): ImageData;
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
/** Forward, contiguous RGB16 strips. The data view is borrowed until the consumer settles. */
export function decodeCR3Rows(file: ArrayBuffer | Blob,
  onStrip: (strip: RGB16Strip) => void | Promise<void>,
  options?: Development & { signal?: AbortSignal, rows?: number }): Promise<Omit<RGB16, 'data'>>;
/** Set streaming to decode ordered rows with one band of lookahead in the next frame. */
export function decodeSequence(files: Iterable<ArrayBuffer | Blob>,
  onStrip: (frame: number, strip: RGB16Strip) => void | Promise<void>,
  options?: Development & { signal?: AbortSignal, streaming?: boolean, rows?: number }): Promise<void>;
export function canvasWriter(canvas: HTMLCanvasElement | OffscreenCanvas): (strip: RGB16Strip) => void;

export interface DNGMetadata {
  cameraModel: string | null;
  width: number;
  height: number;
  bitDepth: number;
  compression: number;
  orientation: number;
  bayer: boolean;
  linear: boolean;
  version: string;
}
export function readDNGMetadata(file: ArrayBuffer | Blob): Promise<DNGMetadata>;
export function extractDNGPreview(file: ArrayBuffer | Blob): Promise<Blob | null>;
export function openDNG(src: string | URL, options?: {signal?: AbortSignal}): {
  readonly bytes: number;
  readonly size: number | undefined;
  metadata(): Promise<DNGMetadata>;
  preview(): Promise<Blob | null>;
  file(): Promise<Blob>;
};
export type DNGSensor = Omit<Metadata,'pattern'> & DNGMetadata & {pattern: Metadata['pattern'] | 'RGB'};
export type DNGImage = Omit<RGB16,'metadata'> & {metadata:DNGSensor};
export function decodeDNGRaw(file: ArrayBuffer | Blob): Promise<DNGSensor & {data:Uint16Array}>;
export function decodeDNG(file: ArrayBuffer | Blob, options?: Development): Promise<DNGImage>;
export function decodeDNGPreview(file: ArrayBuffer | Blob, options?: Development & {maxEdge?:number}): Promise<DNGImage>;
export function decodeDNGStrips(file: ArrayBuffer | Blob,
  onStrip: (strip: RGB16Strip) => void | Promise<void>,
  options?: Development & {signal?:AbortSignal}): Promise<Omit<DNGImage,'data'>>;

export function readCR2Metadata(file: ArrayBuffer | Blob): Promise<Metadata>;
export function extractCR2Preview(file: ArrayBuffer | Blob): Promise<Blob>;
export function openCR2(src: string | URL, options?: {signal?: AbortSignal}): {
  readonly bytes: number;
  readonly size: number | undefined;
  metadata(): Promise<Metadata>;
  preview(): Promise<Blob>;
  file(): Promise<Blob>;
};
export function decodeCR2Raw(file: ArrayBuffer | Blob): Promise<RawImage>;
export function decodeCR2(file: ArrayBuffer | Blob, options?: Development): Promise<RGB16>;
export function decodeCR2Preview(file: ArrayBuffer | Blob, options?: Development & {maxEdge?:number}): Promise<RGB16>;
export const decodeCR2Strips: typeof decodeStrips;
/** Runs on the calling thread. The destination must be the exact uncropped size. */
export function decodeCR2RawInto(file: ArrayBuffer | Blob, destination: Uint16Array): Promise<RawImage>;
/** Synchronous consumer. Copy the borrowed data before returning to retain it. */
export function decodeCR2Segments(file: ArrayBuffer | Blob,
  consume: (segment: {x:number,y:number,width:number,data:Uint16Array}) => void,
  options?: Development): Promise<Omit<RGB16,'data'>>;
