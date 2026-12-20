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
}
export interface Development {
  /** Exposure compensation in stops, from -16 to 16. */
  exposure?: number;
  black?: number;
  white?: number;
  /** Three channel multipliers in RGB order. */
  gains?: number[];
  /** Row-major 3 by 3 color matrix. */
  matrix?: number[];
}
export function readMetadata(file: ArrayBuffer): Promise<Metadata>;
export function extractPreview(file: ArrayBuffer): Promise<Uint8Array>;
export function decodeRaw(file: ArrayBuffer): Promise<RawImage>;
export function decodeCR3(file: ArrayBuffer, options?: Development): Promise<RGB16>;
export function developRaw(raw: RawImage, options?: Development): RGB16;
export function renderPreview(image: RGB16, maxEdge?: number): ImageData;
