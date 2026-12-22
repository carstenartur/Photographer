import {execFileSync} from 'node:child_process';
for (const relaxed of [false,true]) {
  const output = relaxed ? 'dist/render-relaxed.wasm' : 'dist/render.wasm';
  execFileSync(process.execPath, ['kernel/node_modules/assemblyscript/bin/asc.js',
    'kernel/render.ts', '--runtime', 'stub', '--enable', 'simd', '--enable', 'threads',
    ...(relaxed ? ['--enable', 'relaxed-simd'] : []),
    '--sharedMemory', '--maximumMemory', '16384', '--importMemory', '--noAssert',
    '-O3', '-o', output], {stdio:'inherit'});
}
execFileSync(process.execPath, ['kernel/node_modules/assemblyscript/bin/asc.js',
  'kernel/canon.ts', '--runtime', 'stub', '--importMemory', '--noAssert',
  '-O3', '-o', 'dist/canon.wasm'], {stdio:'inherit'});
