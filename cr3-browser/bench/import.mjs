// Use the staged package, including its worker and compiled assets.
import {readFileSync} from 'node:fs';
import {decodeRaw, decodeCR3} from '../target/npm/index.js';

const arg = name => process.argv[process.argv.indexOf('--'+name)+1];
const mode = arg('mode'), workers = Number(arg('workers')), warmup = Number(arg('warmup'));
const decode = mode === 'sensor' ? decodeRaw : decodeCR3;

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
  const file = readFileSync(arg('input'));
  const input = file.byteLength === file.buffer.byteLength ? file.buffer :
    file.buffer.slice(file.byteOffset,file.byteOffset+file.byteLength);
  const {width,height,data} = await decode(input,{workers});
  const total_ms = performance.now()-start, used = process.cpuUsage(cpu);
  const maxrss_kb = process.resourceUsage().maxRSS;
  if (iteration>=0) console.log(JSON.stringify({engine:'npm',node:process.version,mode,workers,
    input:arg('input'),iteration,warmup,width,height,channels:mode==='sensor'?1:3,bits:16,
    total_ms,cpu_ms:(used.user+used.system)/1000,maxrss_kb,fnv1a64:fingerprint(data)}));
}
for (let i=-warmup; i<Number(arg('iterations')); ++i) await trial(i);
