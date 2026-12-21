import { developStrips } from './develop.js';

// One outstanding buffer per decoder. The next strip waits for the main
// thread to finish consuming both halves and return the same allocation.
function sendPair(strip) {
  return new Promise(resolve => {
    self.onmessage = event => resolve(event.data.pair);
    self.postMessage({strip}, [strip.pair.buffer]);
  });
}

self.onmessage = async ({ data: { operation, input, options, raw } }) => {
  try {
    const ranges = (operation === 'rows' || operation === 'rgb') && typeof FileReaderSync === 'function';
    const value = raw
      ? await developStrips(raw, sendPair, options)
      : await (await import('./engine.js')).execute(operation,
          input instanceof Blob && !ranges && !operation.startsWith('cr2') ? await input.arrayBuffer() : input, options, operation==='rows'?sendPair:undefined);
    const buffer = value.data?.buffer ?? value.buffer;
    self.postMessage({ value }, buffer ? [buffer] : []);
  } catch (error) {
    self.postMessage({ error: String(error) });
  }
};
