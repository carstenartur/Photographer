// Use the staged package, including its worker and compiled assets.
import {readFileSync} from 'node:fs';
import {pathToFileURL} from 'node:url';

const arg = name => process.argv[process.argv.indexOf('--'+name)+1];
const mode = arg('mode'), workers = Number(arg('workers')), warmup = Number(arg('warmup'));
const direct = process.argv.includes('--file');
const reuse = process.argv.includes('--reuse');
const entry = process.argv.includes('--package') ? pathToFileURL(arg('package')) :
  new URL(direct ? '../target/npm/node.js' : '../target/npm/index.js',import.meta.url);
const {decodeRaw,decodeCR3,decodeCR3Into,decodeCR3File} = await import(entry);
let destination;
async function read() {
  if (direct) return decodeCR3File(arg('input'),{workers,destination});
  const file = readFileSync(arg('input'));
  const input = file.byteLength === file.buffer.byteLength ? file.buffer :
    file.buffer.slice(file.byteOffset,file.byteOffset+file.byteLength);
  if (destination) return decodeCR3Into(input,destination,{workers});
  return (mode === 'sensor' ? decodeRaw : decodeCR3)(input,{workers});
}

// FNV-1a 64 in two exact 32-bit words. Hash low byte first on all hosts.
function fingerprint(data) {
  let hi = 0xcbf29ce4, lo = 0x84222325;
  for (let i=0; i<data.length; ++i) {
    for (let shift=0; shift<=8; shift+=8) {
      lo = (lo ^ ((data[i]>>shift)&255))>>>0;
      const product = lo*435;
      hi = (Math.imul(hi,435)+(lo<<8)+Math.floor(product/4294967296))>>>0;
      lo = product>>>0;
    }
  }
  return [hi,lo].map(n => n.toString(16).padStart(8,'0')).join('');
}

async function trial(iteration) {
  const cpu = process.cpuUsage(), start = performance.now();
  const {width,height,data} = await read();
  const total_ms = performance.now()-start, used = process.cpuUsage(cpu);
  const maxrss_kb = process.resourceUsage().maxRSS;
  if (destination && data !== destination) throw Error('Destination replaced');
  if (reuse) destination = data;
  if (iteration>=0) console.log(JSON.stringify({engine:'npm',node:process.version,mode,workers,
    input:arg('input'),iteration,warmup,width,height,channels:mode==='sensor'?1:3,bits:16,
    total_ms,cpu_ms:(used.user+used.system)/1000,maxrss_kb,fnv1a64:fingerprint(data)}));
}
for (let i=-warmup; i<Number(arg('iterations')); ++i) await trial(i);
