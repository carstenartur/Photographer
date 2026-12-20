export interface RemoteCR3 {
  readonly size: number | undefined;
  readonly bytes: number;
  thumbnail(): Promise<Blob | null>;
  preview(): Promise<Blob | null>;
  file(): Promise<Blob>;
}
export function openCR3(src: string | URL, options?: {
  signal?: AbortSignal;
  allowFull?: boolean;
}): RemoteCR3;
