import {openAsBlob} from 'node:fs';
import {decodeCR2Segments,readCR2Metadata} from '../../index.js';

for(const file of process.argv.slice(2)) {
  const blob=await openAsBlob(file);
  const {activeArea:[,,width,height]}=await readCR2Metadata(blob);
  const next=new Uint32Array(height);
  let sum=0;
  await decodeCR2Segments(blob,({x,y,width:n,data})=>{
    if(next[y]!==x || n<=0) throw Error('Gap or overlap');
    next[y]+=n;
    for(let i=0;i<3*n;i++) sum+=data[i];
  },{look:'linear'});
  if(!next.every(end=>end===width)) throw Error('Missing pixels');
  console.log(file,sum);
}
