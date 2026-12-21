import {local,openTiff} from './dng.js';
import {lossless} from './lossless.js';

function check(ok) {
  if (!ok) throw Error('Unsupported or damaged Canon CR2 (expected full Bayer RAW)');
}

// Offsets in Canon MakerNotes are relative to the TIFF header.
async function parse(read) {
  async function view(p,n) {
    const b=await read(p,n);
    return new DataView(b.buffer,b.byteOffset,b.byteLength);
  }
  async function directory(p) {
    const n=(await view(p,2)).getUint16(0,true);
    check(n>0 && n<=512);
    const v=await view(p+2,n*12), tags=new Map();
    for(let i=0;i<n*12;i+=12) {
      const type=v.getUint16(i+2,true), count=v.getUint32(i+4,true);
      tags.set(v.getUint16(i,true),{type,count,value:v.getUint32(i+8,true)});
    }
    return (tag,type,count=1)=>{
      const t=tags.get(tag);
      check(t && t.type===type && (count===0 || t.count===count));
      return t.value;
    };
  }
  const header=await view(0,16);
  check(header.getUint32(0)===0x49492a00 && header.getUint32(8)===0x43520200);
  const root=await directory(header.getUint32(4,true));
  const raw=await directory(header.getUint32(12,true));
  const exif=await directory(root(34665,4)), maker=await directory(exif(37500,7,0));
  const sensor=await view(maker(224,3,17),18);
  const word=i=>sensor.getUint16(i*2,true);
  const width=word(1),height=word(2),left=word(5),top=word(6);
  const w=word(7)+1-left,h=word(8)+1-top;
  check(raw(259,3)===6 && width*height<=40000000 && w>=2 && h>=2 &&
    left+w<=width && top+h<=height && !(left%2 || top%2));
  const slices=await view(raw(50752,3,3),6);
  const count=slices.getUint16(0,true), span=slices.getUint16(2,true), last=slices.getUint16(4,true);
  check(count<=64 && span>0 && last>0 && count*span+last===width);
  const cameraModel=new TextDecoder().decode(await read(root(272,2,0),32)).split('\0')[0];
  const version={'Canon EOS 7D':7,'Canon EOS 5D Mark III':10,'Canon EOS 6D':10,'Canon EOS 80D':13}[cameraModel];
  const color=await view(maker(0x4001,3,0),134);
  check(version && color.getUint16(0,true)===version);
  const green=color.getUint16(128,true);
  const gains=[color.getUint16(126,true)/green,1,color.getUint16(132,true)/green];
  check(gains.every(g=>g>0 && g<16));
  const offset=raw(273,4),length=raw(279,4);
  const jpeg=await view(offset,90);
  check(jpeg.getUint16(0)===0xffd8 && jpeg.getUint16(2)===0xffc4);
  const pos=4+jpeg.getUint16(4);
  check(pos<=80 && jpeg.getUint16(pos)===0xffc3 && jpeg.getUint8(pos+4)===14 &&
    jpeg.getUint16(pos+5)===height && jpeg.getUint16(pos+7)*jpeg.getUint8(pos+9)===width &&
    [2,4].includes(jpeg.getUint8(pos+9)));
  const meta={cameraModel,width,height,bitDepth:14,activeArea:[left,top,w,h],
    orientation:root(274,3),iso:exif(34855,3),gains,black:version===13?512:2048,white:16383,
    pattern:version===7?'GBRG':'RGGB',frames:1,lensModel:null,focalLengthMm:0,
    profile:null,pictureStyle:0,toneSupported:false,matrix:[1.7,-.6,-.1,-.2,1.4,-.2,0,-.4,1.4]};
  return {meta,offset,length,count,span,last,start:root(273,4),size:root(279,4)};
}
async function preview({start,size},read) {
  check(size>=4 && size<=12*1024*1024);
  const bytes=await read(start,size);
  check(bytes[0]===255 && bytes[1]===216);
  return new Blob([bytes],{type:'image/jpeg'});
}
export function openCR2(src,options) {
  return openTiff(src,options,parse,p=>p.meta,preview);
}
export async function readCR2Metadata(file) { return (await parse(local(file))).meta; }
export async function extractCR2Preview(file) {
  const read=local(file);
  return preview(await parse(read),read);
}
export async function processCR2(operation,file,options,destination,consume) {
  const read=local(file);
  const {meta,offset,length,count,span,last}=await parse(read);
  const {width,height}=meta;
  const edge=options?.maxEdge??1600;
  check(Number.isInteger(edge)&&edge>=1&&edge<=8192);
  const [left,top,w,h]=meta.activeArea;
  const step=2*Math.ceil(Math.max(w,h)/(2*edge));
  const cols=Math.ceil((w-1)/step), rows=Math.ceil((h-1)/step);
  const reduced=operation==='cr2Quick';
  if(destination!==undefined) {
    check(destination instanceof Uint16Array && destination.length===width*height &&
      destination.buffer!==file && operation==='cr2Raw');
  }
  const rgb=operation==='cr2RGB'
    ? (await import('./develop.js')).canonRows(meta,cr2Options(options),consume) : null;
  const data=rgb?null:destination??new Uint16Array(reduced?4*cols*rows:width*height);
  function collect(row,y,start,n) {
    const v=y-top;
    if(v<0 || v%step>1 || v>=rows*step) return;
    const dest=4*cols*Math.floor(v/step)+2*(v%step);
    // Each half of a Bayer cell may fall in a different slice.
    for(let i=Math.max(0,Math.floor((start-left)/step));i<cols;i++) {
      const x=left+i*step;
      if(x>=start+n) break;
      if(x>=start) data[dest+4*i]=row[x];
      if(x+1>=start && x+1<start+n) data[dest+4*i+1]=row[x+1];
    }
  }
  const window=file instanceof Blob ? {length,read:(p,n)=>read(offset+p,n)} : null;
  const input=await read(offset,window?Math.min(length,524288):length);
  // JPEG predictors follow scan order. Place each reconstructed sample directly
  // into its final slice without a second full-frame buffer.
  await lossless(input,width,height,null,{count,span,last,data,window,quick:rgb?rgb.collect:reduced?collect:null});
  if(rgb) return rgb.result;
  if(reduced) {
    const {developCells}=await import('./develop.js');
    return developCells({...meta,data},cols,rows,cr2Options(options));
  }
  return {...meta,data};
}

// Display-only default. Linear exports keep the sensor exposure.
export function cr2Options(options={}) {
  const exposure=options.look==='linear' || options.cameraTone===false ? 0 : 0.45;
  return {look:'natural',exposure,...options};
}

// Run inside a caller-owned worker to keep a reusable destination local.
export function decodeCR2RawInto(file,destination) {
  if(!(destination instanceof Uint16Array)) throw TypeError('Expected Uint16Array');
  return processCR2('cr2Raw',file,undefined,destination);
}

// Borrowed RGB16 view, valid only during the callback, in vertical slice order.
export function decodeCR2Segments(file,consume,options) {
  if(typeof consume!=='function') throw TypeError('Missing CR2 segment consumer');
  return processCR2('cr2RGB',file,options,undefined,consume);
}
