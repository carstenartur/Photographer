export class CR3Image extends HTMLElement {
  develop(full?: boolean, look?: 'camera' | 'natural' | 'linear'): Promise<void>;
}
export interface CR3Stage {
  stage: 'thumbnail' | 'preview' | 'raw' | 'full';
  ms: number;
  bytes: number;
  size: number;
}
declare global {
  interface HTMLElementTagNameMap { 'cr3-image': CR3Image }
  interface HTMLElementEventMap { cr3stage: CustomEvent<CR3Stage>; cr3error: CustomEvent<Error> }
}
