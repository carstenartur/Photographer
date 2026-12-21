// SIMD workers only need TeaVM if they inspect the directory or decode a fallback partition.
async function execute(...args) {
  const engine = await import('./engine.js');
  return engine.execute(...args);
}

const port = typeof self === 'undefined' ? (await import('node:worker_threads')).parentPort : self;

// One frame owns the pool. Reuse its Wasm instance for all strip tasks.
// The module only retains the pool's shared scratch memory.
let kernel;

async function executeTask({input, memory, part, parts, module, task, args}) {
  if (task === 'directory') return execute('directory', input);
  if (task === 'decode') {
    const output = new Int16Array(memory.buffer, args[0], args[1]);
    await execute('partition', input, {part, parts, output});
    return;
  }
  if (module) kernel = new WebAssembly.Instance(module, {env:{memory}}).exports;
  switch (task) {
    case 'lossless':
      for (const plane of args) kernel.lossless(...plane);
      return;
    case 'render': return kernel.render(...args);
    case 'correct': return kernel.correct(...args);
    default: throw Error('Unknown CR3 worker task');
  }
}

async function receive(data) {
  try {
    port.postMessage({value:await executeTask(data)});
  } catch (e) {
    port.postMessage({error:String(e)});
  }
}
if (port.on) port.on('message', receive);
else port.onmessage = event => receive(event.data);
