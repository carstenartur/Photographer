import {decodeCR3Rows} from '../../index.js';
import {openAsBlob} from 'node:fs';
import {basename} from 'node:path';
import {createHash} from 'node:crypto';

for(const name of process.argv.slice(2)) {
  let reference;
  for(const rows of [32,8,64,16,128,32,32,128,16,64,8]) {
    const start=performance.now(), hash=createHash('sha256');
    await decodeCR3Rows(await openAsBlob(name),({data})=>{hash.update(data);},{rows});
    const digest=hash.digest('hex');
    if(reference && digest!==reference) throw Error('Output changed');
    if(reference) console.log('node',basename(name),rows,performance.now()-start,digest);
    reference=digest;
  }
}
