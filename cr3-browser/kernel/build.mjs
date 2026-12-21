import {execFileSync} from 'node:child_process';
execFileSync(process.execPath, ['kernel/node_modules/assemblyscript/bin/asc.js',
  'kernel/render.ts', '--runtime', 'stub', '--enable', 'simd', '--enable', 'threads',
  '--sharedMemory', '--maximumMemory', '16384', '--importMemory', '--noAssert',
  '-O3', '-o', 'dist/render.wasm'], {stdio:'inherit'});
execFileSync(process.execPath, ['kernel/node_modules/assemblyscript/bin/asc.js',
  'kernel/canon.ts', '--runtime', 'stub', '--importMemory', '--noAssert',
  '-O3', '-o', 'dist/canon.wasm'], {stdio:'inherit'});
