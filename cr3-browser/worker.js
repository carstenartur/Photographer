import { execute } from './engine.js';

self.onmessage = async ({ data: { operation, input, options } }) => {
  try {
    const value = await execute(operation, input instanceof Blob ? await input.arrayBuffer() : input, options);
    const buffer = value.data?.buffer ?? value.buffer;
    self.postMessage({ value }, buffer ? [buffer] : []);
  } catch (error) {
    self.postMessage({ error: String(error) });
  }
};
