import {decodeCR2Raw} from '../../index.js';
import fs from 'node:fs';
for(let i=0;i<4;i++){
 const start=performance.now(), raw=await decodeCR2Raw(fs.readFileSync(process.argv[2]).buffer);
 console.log(performance.now()-start,raw.data[0]);
}
