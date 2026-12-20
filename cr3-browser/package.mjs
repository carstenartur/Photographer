import {execFileSync} from 'node:child_process';
import {cpSync, mkdirSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import assert from 'node:assert/strict';

const [version, parent] = process.argv.slice(2);
assert.equal(version, parent, 'Maven module and parent must agree');
assert.match(version, /^\d+\.\d+\.\d+(-[a-zA-Z0-9.-]+)?$/);
const manifest = JSON.parse(readFileSync('package.json', 'utf8'));
assert.equal(manifest.private, true);
assert.equal(manifest.version, undefined, 'Only the Maven reactor sets versions');
manifest.version = version;
manifest.private = version.endsWith('-SNAPSHOT');
delete manifest.scripts;
const stage = 'target/npm';
rmSync(stage, {recursive:true, force:true});
mkdirSync(stage, {recursive:true});
for (const path of [...manifest.files, 'README.md', 'LICENSE']) {
  cpSync(path, stage + '/' + path, {recursive:true});
}
writeFileSync(stage + '/package.json', JSON.stringify(manifest, null, 2) + '\n');
const [pack] = JSON.parse(execFileSync(process.execPath, [process.env.npm_execpath,
  'pack', '--ignore-scripts', '--json', '--pack-destination', '..'], {cwd:stage, encoding:'utf8'}));
assert.equal(pack.version, version);
assert.equal(pack.name, manifest.name);
const files = pack.files.map(entry => entry.path);
for (const path of manifest.files) {
  assert.ok(files.some(f => f === path || f.startsWith(path + '/')), 'Missing ' + path);
}
assert.ok(!files.some(f => f.includes('node_modules/') || f.endsWith('.cr3')));
writeFileSync('target/pack.json', JSON.stringify(pack, null, 2) + '\n');
console.log(pack.filename, pack.integrity);
