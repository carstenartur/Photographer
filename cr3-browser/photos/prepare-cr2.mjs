// Populate a local gallery or a Pages staging directory from verified CC0 files.
import {readFileSync,writeFileSync,mkdirSync,existsSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import {extractCR2Preview} from '../cr2.js';

const output=process.argv[2]??'photos';
mkdirSync(output,{recursive:true});
for (const line of readFileSync(new URL('SOURCES.txt',import.meta.url),'utf8').split('\n')) {
  const [id,hash,url]=line.split(' ');
  if (!url?.endsWith('.CR2')) continue;
  const path=output+'/'+id+'.cr2';
  const file=existsSync(path)?readFileSync(path):execFileSync('curl',['-fsSL','--retry','3',url],{maxBuffer:128*1024*1024});
  if (createHash('sha256').update(file).digest('hex')!==hash) throw Error('Wrong file: '+id);
  const jpeg=await extractCR2Preview(new Blob([file]));
  if (!existsSync(path)) writeFileSync(path,file,{flag:'wx'});
  for(let offset=0,i=0;offset<file.length;offset+=4500000,i++) {
    writeFileSync(path+'.'+i,file.subarray(offset,offset+4500000));
  }
  execFileSync('convert',['jpeg:-','-thumbnail','360x240','-strip',output+'/'+id+'.jpg'],
    {input:Buffer.from(await jpeg.arrayBuffer())});
}
