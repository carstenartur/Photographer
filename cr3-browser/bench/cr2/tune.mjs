// Sweep the same full Bayer output on four bodies. Require actual WASM execution.
import fs from 'node:fs';
import {createHash} from 'node:crypto';
const source=new URL('../../lossless.js',import.meta.url);
const code=fs.readFileSync(source,'utf8').replaceAll('import.meta.url',JSON.stringify(source.href));
const kernels=new Map();
for(const bits of [10,12,14,16,11,13,15]) {
  const text=code.replace(/const PREFIX=\d+;/,'const PREFIX='+bits+';');
  kernels.set(bits,(await import('data:text/javascript;base64,'+Buffer.from(text).toString('base64'))).lossless);
}
for(const [i,id] of [799,771,131,1294].entries()) {
  const file=fs.readFileSync(id+'.cr2');
  const raw=file.readUInt32LE(12);
  function tag(t){
    for(let i=0;i<file.readUInt16LE(raw);i++){
      const p=raw+2+12*i;
      if(file.readUInt16LE(p)===t) return file.readUInt32LE(p+8);
    }
    throw Error('Missing CR2 tag');
  }
  const offset=tag(273),s=tag(50752),jpeg=file.subarray(offset,offset+tag(279));
  const count=file.readUInt16LE(s),span=file.readUInt16LE(s+2),last=file.readUInt16LE(s+4);
  const width=count*span+last,height=jpeg.readUInt16BE(9+jpeg.readUInt16BE(4));
  const data=new Uint16Array(width*height);
  let hash;
  const order=[...kernels.keys()];
  for(const bits of order.slice(i).concat(order.slice(0,i))){
    const times=[];
    for(let k=0;k<4;k++){
      const start=performance.now();
      await kernels.get(bits)(jpeg,width,height,null,{count,span,last,data,wasm:true});
      times.push(performance.now()-start);
    }
    const actual=createHash('sha256').update(data).digest('hex');
    hash??=actual;
    if(hash!==actual) throw Error('Sensor mismatch');
    console.log(bits,times.slice(1).sort((a,b)=>a-b)[1],id,hash);
  }
}
