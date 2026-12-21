import {decodeCR2Raw,decodeCR2} from '../../index.js';
import fs from 'node:fs';
const decode=process.argv[3]==='raw'?decodeCR2Raw:decodeCR2;
console.log(Math.round(process.memoryUsage.rss()/1024));
async function run(){
  const start=performance.now();
  const image=await decode(await fs.openAsBlob(process.argv[2]),{look:'linear'});
  console.log(performance.now()-start,image.data[0]);
}
for(let i=0;i<4;i++) await run();
