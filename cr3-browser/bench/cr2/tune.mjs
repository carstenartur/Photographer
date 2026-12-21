import fs from 'node:fs';
import {performance} from 'node:perf_hooks';
const jpg=fs.readFileSync('799.cr2').subarray(2104996,2104996+21102442);
const code=fs.readFileSync('../../lossless.js','utf8');
const data=new Uint16Array(5568*3708);
for(const prefix of [10,12,14,16,11,13,15]){
 const {lossless}=await import('data:text/javascript;base64,'+Buffer.from(code.replace('PREFIX=13','PREFIX='+prefix)).toString('base64'));
 const times=[];
 for(let i=0;i<4;i++){
 let t=performance.now();await lossless(jpg,5568,3708,null,{count:1,span:2784,last:2784,data});
 times.push(performance.now()-t);
 }
 console.log(prefix,times.slice(1).sort((a,b)=>a-b)[1]);
}
