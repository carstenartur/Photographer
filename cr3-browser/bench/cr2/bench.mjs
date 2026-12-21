import {decodeCR2Raw,decodeCR2RawInto} from '../../index.js';
import fs from 'node:fs';
let data;
for(let i=0;i<4;i++){
 const start=performance.now(), file=await fs.openAsBlob(process.argv[2]);
 const raw=data?await decodeCR2RawInto(file,data):await decodeCR2Raw(file);
 data=raw.data;
 console.log(performance.now()-start,data[0]);
}
