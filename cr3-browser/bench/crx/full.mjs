import {decodeCR3} from '../../index.js';
import {openAsBlob} from 'node:fs';

for(let i=0;i<4;i++) {
  const start = performance.now();
  const image = await decodeCR3(await openAsBlob(process.argv[2]));
  if(image.bitDepth!==16 || image.data.length!==image.width*image.height*3) throw Error('Expected RGB16');
  console.log(performance.now()-start, image.data[0]);
}
