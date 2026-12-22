import {openCR3} from './http.js';

export class CR3Image extends HTMLElement {
  static observedAttributes = ['src', 'loading', 'width', 'alt', 'controls', 'allow-full'];
  #run;
  #observer;
  #root = this.attachShadow({mode:'open'});
  #button;
  #canvas;
  #out;

  constructor() {
    super();
    this.#root.innerHTML = `
      <style>
        :host{display:block;max-width:100%;font:inherit}
        figure{margin:0;max-width:100%}
        .frame{background:center/contain no-repeat;border-radius:6px}
        canvas{display:block;width:100%;aspect-ratio:3/2;object-fit:contain;background:#15191a;border-radius:6px}
        output{display:block;font:normal .85rem/1.5 system-ui;font-variant-numeric:tabular-nums;margin:.55rem 0}
        button,a{display:inline-block;font:inherit;color:inherit;cursor:pointer;padding:.6em .8em;
          border:1px solid currentColor;border-radius:6px;background:transparent;text-decoration:none}
        button:disabled{opacity:.5;cursor:progress}
        nav{display:flex;gap:.45rem;flex-wrap:wrap;font-size:.88rem}
        [hidden]{display:none}
      </style>
      <figure><div class="frame"><canvas role="img"></canvas></div><section hidden><output aria-live="polite"></output>
      <nav><button disabled>RAW-Vorschau</button><button>Zoom</button><a download>Original</a></nav>
      </section></figure>`;
    this.#canvas = this.#root.querySelector('canvas');
    this.#out = this.#root.querySelector('output');
    const [button, zoom] = this.#root.querySelectorAll('button');
    this.#button = button;
    button.onclick = () => this.develop().catch(() => {});
    zoom.onclick = () => {
      const c = this.#canvas;
      if (c.requestFullscreen) c.requestFullscreen().catch(() => {});
      else {
        const open = c.style.position === 'fixed';
        c.style.cssText = open ? '' : 'position:fixed;inset:0;height:100%;z-index:2147483647';
        c.onclick = () => { c.style.cssText = ''; };
      }
    };
  }
  connectedCallback() { this.#start(); }
  disconnectedCallback() {
    this.#observer?.disconnect();
    this.#observer = null;
    this.#run?.abort.abort();
    this.#run = null;
    this.#canvas.parentElement.style.backgroundImage = '';
    this.#canvas.width = 0;
    this.#canvas.style.visibility = '';
  }
  attributeChangedCallback(name) {
    if (!this.isConnected) return;
    if (['width','alt','controls'].includes(name)) this.#layout();
    else this.#start();
  }
  #layout() {
    this.#root.querySelector('section').hidden = !this.hasAttribute('controls');
    const width = Number(this.getAttribute('width'));
    this.#root.querySelector('figure').style.width = width > 0 ? width + 'px' : '';
    this.#canvas.setAttribute('aria-label', this.getAttribute('alt') || 'Canon RAW');
  }
  #start() {
    this.disconnectedCallback();
    this.#layout();
    this.#button.disabled = true;
    this.#button.textContent = 'RAW-Vorschau';
    this.#root.querySelector('a').removeAttribute('href');
    this.#out.textContent = '';
    const src = this.getAttribute('src');
    if (!src) return;
    const load = () => {
      const run = this.#run = {abort:new AbortController(), start:performance.now()};
      this.#load(run, src).catch(e => this.#error(run, e));
    };
    if (this.getAttribute('loading') === 'lazy' && globalThis.IntersectionObserver) {
      const observer = this.#observer = new IntersectionObserver(entries => {
        if (observer !== this.#observer) return;
        if (entries.some(e => e.isIntersecting) && !this.#run && this.isConnected) {
          this.#observer.disconnect();
          load();
        }
      });
      this.#observer.observe(this);
    } else load();
  }
  #error(run, error) {
    if (run !== this.#run) return;
    this.#out.textContent = String(error.message);
    this.#button.disabled = !run.reader;
    this.dispatchEvent(new CustomEvent('cr3error', {detail:error}));
  }
  async #show(run, stage, source, started, label) {
    const canvas = this.#canvas;
    if (source instanceof Blob) {
      const image = new Image();
      image.src = URL.createObjectURL(source);
      try {
        await image.decode();
        run.abort.signal.throwIfAborted();
        const scale = run.cr2 ? Math.min(1,1620/Math.max(image.naturalWidth,image.naturalHeight)) : 1;
        canvas.width = Math.round(image.naturalWidth*scale);
        canvas.height = Math.round(image.naturalHeight*scale);
        canvas.getContext('2d', {willReadFrequently:true}).drawImage(image, 0, 0, canvas.width, canvas.height);
      } finally { URL.revokeObjectURL(image.src); }
    } else if (source) {
      canvas.width = source.width;
      canvas.height = source.height;
      canvas.getContext('2d', {willReadFrequently:true}).putImageData(source, 0, 0);
    }
    if (this.comparisonTransform) {
      // Keep the frame fixed, including for the 4:3 gallery sample.
      const frame = canvas.parentElement;
      frame.style.cssText += ';overflow:hidden;margin:auto;width:var(--comparison-width,100%);aspect-ratio:' +
        (this.style.getPropertyValue('--comparison-width') === '100%' ? '3/2' : '4/3');
      canvas.style.aspectRatio = 'inherit';
      canvas.style.objectFit = 'fill';
      canvas.style.transformOrigin = '0 0';
      canvas.style.transform = this.comparisonTransform(stage);
    }
    await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    run.abort.signal.throwIfAborted();
    const ms = Math.round(performance.now() - started);
    const {bytes, size} = run.reader;
    this.#out.textContent = [label, ms + ' ms', (bytes / 1e6).toFixed(3) + ' / ' +
      (size / 1e6).toFixed(1) + ' MB'].join(' · ');
    this.dispatchEvent(new CustomEvent('cr3stage', {detail:{stage, ms, bytes, size}}));
  }
  async #load(run, src) {
    this.#out.textContent = 'Vorschau wird geladen …';
    run.dng = /[.]dng$/i.test(new URL(src,document.baseURI).pathname);
    run.cr2 = /[.]cr2$/i.test(new URL(src,document.baseURI).pathname);
    const open = this.galleryReader ?? (run.cr2 ? (await import('./cr2.js')).openCR2 : run.dng ? (await import('./dng.js')).openDNG : openCR3);
    run.abort.signal.throwIfAborted();
    const reader = run.reader = open(src, {signal:run.abort.signal, allowFull:this.hasAttribute('allow-full')});
    this.#root.querySelector('a').href = src;
    const thumb = await reader.thumbnail?.();
    if (thumb) {
      try {
        await this.#show(run, 'thumbnail', thumb, run.start, 'Miniatur');
      } catch (error) {
        // A corrupt optional thumbnail must not suppress the camera JPEG.
        if (run.abort.signal.aborted) throw error;
      }
    }
    const jpeg = await reader.preview();
    if (jpeg) {
      await this.#show(run, 'preview', jpeg, run.start, 'Kamera-JPEG');
      run.jpeg = jpeg;
    }
    else if (!thumb) this.#out.textContent = 'Kein eingebettetes Vorschaubild';
    this.#button.disabled = false;
  }
  async #full(run, file, decoder, look) {
    // Compositing a partially drawn large canvas every frame can cause the
    // browser to retain multiple copies. Keep the small JPEG visible instead.
    const canvas = this.#canvas;
    const url = run.jpeg && URL.createObjectURL(run.jpeg);
    try {
      if (url) canvas.parentElement.style.backgroundImage = 'url("' + url + '")';
      canvas.style.visibility = 'hidden';
      const decode = run.cr2 ? decoder.decodeCR2Strips : run.dng ? decoder.decodeDNGStrips : decoder.decodeCR3Rows;
      return await decode(file, decoder.canvasWriter(canvas), {look, signal:run.abort.signal});
    } finally {
      if (url) URL.revokeObjectURL(url);
      if (run === this.#run) {
        canvas.parentElement.style.backgroundImage = '';
        canvas.style.visibility = '';
      }
    }
  }
  async develop(full = false, look) {
    const run = this.#run;
    if (!run?.reader || this.#button.disabled) throw Error('Image not ready');
    const started = performance.now();
    this.#button.disabled = true;
    try {
      look ??= run.dng || run.cr2 ? 'natural' : 'camera';
      if (run.raw && run.look === look && !full && run.jpeg) {
        await this.#show(run, 'preview', run.jpeg, started, 'Kamera-JPEG');
        run.raw = false;
        this.#button.textContent = 'RAW-Vorschau';
      } else {
        this.#out.textContent = 'RAW wird entwickelt …';
        const [file, decoder] = await Promise.all([run.reader.file(), import('./index.js')]);
        run.abort.signal.throwIfAborted();
        const rgb = full
          ? await this.#full(run, file, decoder, look)
          : await (run.cr2 ? decoder.decodeCR2Preview : run.dng ? decoder.decodeDNGPreview : decoder.decodePreview)(file, {look});
        run.abort.signal.throwIfAborted();
        const info = rgb.metadata;
        const label = [info.cameraModel, run.dng ? 'DNG' : 'ISO ' + info.iso, rgb.width + ' × ' + rgb.height,
          rgb.corrected ? 'Optik korrigiert' : 'Ohne Profil'].join(' · ');
        await this.#show(run, full ? 'full' : 'raw', full ? null : decoder.renderPreview(rgb), started, label);
        run.look = look;
        run.raw = true;
        this.#button.textContent = run.jpeg ? 'Kamera-JPEG' : 'RAW-Vorschau';
      }
    } catch (error) {
      this.#error(run, error);
      throw error;
    } finally {
      if (run === this.#run) {
        this.#button.disabled = false;
      }
    }
  }
}
if (!customElements.get('cr3-image')) customElements.define('cr3-image', CR3Image);
