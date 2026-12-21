import {lossless} from './lossless.js';
// Classic TIFF offsets, bounded directory traversal and sparse range reads.
const limit = 128 * 1024 * 1024;
const tags = new Set([254,256,257,258,259,262,266,272,273,274,277,278,279,284,317,
  322,323,324,325,330,513,514,33421,33422,50706,50708,50710,50711,50712,50713,
  50714,50715,50716,50717,50719,50720,50721,50722,50727,50728,50829]);
function check(ok, message='Invalid DNG') {
  if (!ok) throw Error(message);
}
export function local(file) {
  check(file instanceof ArrayBuffer || file instanceof Blob);
  const size = file.byteLength ?? file.size;
  check(size>=16 && size<=limit);
  return async (p,n) => {
    check(p>=0 && n>0 && p+n<=size);
    return file instanceof Blob ? new Uint8Array(await file.slice(p,p+n).arrayBuffer())
      : new Uint8Array(file,p,n);
  };
}
async function directories(read) {
  const view = async (p,n) => {
    const b = await read(p,n);
    return new DataView(b.buffer,b.byteOffset,b.byteLength);
  };
  const header = await view(0,8);
  const le = header.getUint16(0)===0x4949;
  check((le || header.getUint16(0)===0x4d4d) && header.getUint16(2,le)===42);
  const queue=[header.getUint32(4,le)], seen=new Set(), pages=[];
  let budget=2**21;
  while (queue.length) {
    const p=queue.shift();
    if (!p || seen.has(p)) continue;
    check(seen.size<32);
    seen.add(p);
    const count=(await view(p,2)).getUint16(0,le);
    check(count<=1024);
    const dir=await view(p+2,count*12+4), page={};
    for (let i=0;i<count*12;i+=12) {
      const tag=dir.getUint16(i,le);
      if (!tags.has(tag)) continue;
      const type=dir.getUint16(i+2,le), n=dir.getUint32(i+4,le);
      const step=({1:1,2:1,3:2,4:4,5:8,7:1,9:4,10:8,13:4})[type];
      check(step && n>0 && n<=65536 && (budget-=n*step)>=0);
      const v=await view(n*step<=4?p+2+i+8:dir.getUint32(i+8,le),n*step);
      const a=[];
      for(let j=0;j<v.byteLength;j+=step) {
        const get=k=>type===10||type===9?v.getInt32(k,le):v.getUint32(k,le);
        const x=step===1?v.getUint8(j):step===2?v.getUint16(j,le):step===4?get(j):get(j)/get(j+4);
        check(Number.isFinite(x));
        a.push(x);
      }
      page[tag]=a;
    }
    pages.push(page);
    if(page[330]) {
      check(page[330].length<=32);
      queue.push(...page[330]);
    }
    queue.push(dir.getUint32(count*12,le));
  }
  check(pages[0]?.[50706]?.[0]===1,'Missing DNG version');
  const raw=pages.find(d=>[32803,34892].includes(d[262]?.[0]) && !(d[254]?.[0]&1));
  return {le,pages,raw};
}
function summary({pages,raw}) {
  const d=raw??pages[0], root=pages[0];
  check(d[256]?.[0]>0 && d[257]?.[0]>0 && d[258]?.[0]>0, "Missing DNG dimensions");
  const model=new TextDecoder().decode(Uint8Array.from(root[50708]??root[272]??[])).replace(/\0.*$/s,'').trim();
  return {cameraModel:model||null,width:d[256]?.[0],height:d[257]?.[0],
    bitDepth:d[258]?.[0],compression:d[259]?.[0]??1,orientation:root[274]?.[0]??1,
    bayer:raw?.[262]?.[0]===32803,linear:raw?.[262]?.[0]===34892,version:root[50706].join('.')};
}
async function embedded({pages},read) {
  const previews=pages.filter(d=>d[262]?.[0]!==32803 && d[262]?.[0]!==34892 &&
    (d[513] || (d[259]?.[0]===7 && d[273]?.length===1)));
  for (const d of previews.sort((a,b)=>b[256]?.[0]*b[257]?.[0]-a[256]?.[0]*a[257]?.[0])) {
    const p=(d[513]??d[273])[0], n=(d[514]??d[279])?.[0];
    if (!(n>=4 && n<=8*1024*1024)) continue;
    const bytes=await read(p,n);
    if(bytes[0]===255 && bytes[1]===216) return new Blob([bytes],{type:'image/jpeg'});
  }
  return null;
}
export async function readDNGMetadata(file) { return summary(await directories(local(file))); }
export async function extractDNGPreview(file) {
  const read=local(file);
  return embedded(await directories(read),read);
}
export function openDNG(src,options) {
  return openTiff(src,options,directories,summary,embedded);
}
export function openTiff(src,{signal}={},directories,summary,embedded) {
  const url=new URL(src,globalThis.document?.baseURI);
  check(['http:','https:'].includes(url.protocol));
  const cache=[];
  let size, version, bytes=0, parsed, queue=Promise.resolve();
  async function fetchPart(p,end) {
    signal?.throwIfAborted();
    const response=await fetch(url,{signal,headers:{Range:'bytes='+p+'-'+(end-1)}});
    const h=response.headers, match=/^bytes (\d+)-(\d+)\/(\d+)$/.exec(h.get('Content-Range'));
    const id=h.get('ETag')||h.get('Last-Modified');
    if(response.status!==206 || !match || +match[1]!==p || +match[3]>limit ||
       +match[3]<16 || +match[2]+1!==Math.min(end,+match[3]) ||
       (size && (size!==+match[3] || id!==version))) {
      await response.body?.cancel();
      throw Error('Invalid DNG range or changed file');
    }
    size=+match[3]; version=id;
    const data=new Uint8Array(+match[2]+1-p), reader=response.body.getReader();
    let used=0;
    try {
      for (;;) {
        const {done,value}=await reader.read();
        if(done) break;
        data.set(value,used); used+=value.length;
      }
    } finally { await reader.cancel(); }
    check(used===data.length,'Truncated DNG response');
    bytes+=used;
    cache.push({p,end:p+used,data});
    cache.sort((a,b)=>a.p-b.p);
  }
  async function read(p,n,full=false) {
    check(Number.isSafeInteger(p) && p>=0 && n>0 && p+n<=(size??limit));
    const end=p+n;
    let pos=p;
    while(pos<end) {
      const next=cache.find(c=>c.end>pos);
      if(next && next.p<=pos) { pos=next.end; continue; }
      check(cache.length<128,'Too many DNG ranges');
      const stop=Math.min(next?.p??size??limit,Math.max(pos+16384,end));
      check(full || bytes+stop-pos<=16*1024*1024,'DNG preview budget exceeded');
      await fetchPart(pos,stop);
      check(end<=size);
    }
    const parts=cache.filter(c=>c.end>p && c.p<end).map(c=>c.data.subarray(Math.max(0,p-c.p),end-c.p));
    if(full) return new Blob(parts);
    if(parts.length===1) return parts[0];
    const out=new Uint8Array(n);
    let at=0;
    for(const part of parts) { out.set(part,at); at+=part.length; }
    return out;
  }
  function serial(fn) {
    const task=queue.then(fn);
    queue=task.catch(()=>{});
    return task;
  }
  const parse=()=>parsed??=directories(read);
  return {
    get bytes(){return bytes;}, get size(){return size;},
    metadata:()=>serial(async()=>summary(await parse())),
    preview:()=>serial(async()=>embedded(await parse(),read)),
    file:()=>serial(async()=>{if(!size) await read(0,8);return read(0,size,true);})
  };
}

// Approximate a daylight camera-to-linear-sRGB transform. Normalize the rows
// after undoing the balance applied by the shared developer.
function colours(tags) {
  const neutral=tags[50728]??[1,1,1];
  check(neutral.length===3 && neutral.every(x=>x>0));
  const gains=neutral.map(x=>neutral[1]/x);
  const matrix=tags[50722]??tags[50721];
  if (!matrix) return {gains,matrix:[1,0,0,0,1,0,0,0,1]};
  check(matrix.length===9);
  const [a,b,c,d,e,f,g,h,i]=matrix;
  const inv=[e*i-f*h,c*h-b*i,b*f-c*e,f*g-d*i,a*i-c*g,c*d-a*f,d*h-e*g,b*g-a*h,a*e-b*d];
  check(Math.abs(a*inv[0]+b*inv[3]+c*inv[6])>1e-10);
  const rgb=[3.24045,-1.53714,-.49853,-.96927,1.87601,.04156,.05564,-.20403,1.05723];
  const out=[];
  for(let r=0;r<9;r+=3) {
    const row=gains.map((gain,j)=>(rgb[r]*inv[j]+rgb[r+1]*inv[j+3]+rgb[r+2]*inv[j+6])/gain);
    const sum=row[0]+row[1]+row[2];
    check(Math.abs(sum)>1e-9);
    out.push(...row.map(x=>x/sum));
  }
  return {gains,matrix:out};
}
function unpack(bytes,le,bits,w,h,write) {
  const stride=Math.ceil(w*bits/8);
  check(bytes.length>=stride*h,'Truncated DNG pixels');
  const view=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
  for(let y=0;y<h;y++) {
    let pos=stride*y, value=0, left=0;
    for(let x=0;x<w;x++) {
      if(bits===16) {write(x,y,view.getUint16(pos,le));pos+=2;continue;}
      while(left<bits) {value=value<<8|bytes[pos++];left+=8;}
      left-=bits;
      write(x,y,(value>>>left)&((1<<bits)-1));
    }
  }
}
async function mosaic(file) {
  const read=local(file), info=await directories(read), d=info.raw;
  check(d,'Expected Bayer or LinearRaw DNG');
  const channels=info.raw[262][0]===34892?3:1;
  check((d[284]?.[0]??1)===1 && d[258]?.length===channels &&
    d[258].every(b=>b===d[258][0]),'Expected chunky equal-depth DNG');
  const meta=summary(info), {width:w,height:h,bitDepth:bits,compression}=meta;
  check(Number.isInteger(w)&&Number.isInteger(h)&&w>=2&&h>=2&&w<=65536&&h<=65536&&w*h*channels<=96000000 && w*h<=64000000);
  check([10,12,14,16].includes(bits) && (d[277]?.[0]??1)===channels && (d[266]?.[0]??1)===1 &&
    (d[317]?.[0]??1)===1 && (d[50711]?.[0]??1)===1,'Unsupported DNG encoding');
  check(compression===1 || compression===7,'Unsupported DNG compression');
  let pattern='RGB';
  if(channels===1) {
    check(d[33421]?.join()==='2,2' && d[33422]?.length===4,'Expected 2x2 CFA');
    pattern=d[33422].map(k=>'RGB'[(d[50710]??[0,1,2])[k]]).join('');
    check(['RGGB','BGGR','GBRG','GRBG'].includes(pattern),'Unsupported DNG CFA');
  }
  const [top,left,bottom,right]=d[50829]??[0,0,h,w];
  const [x,y]=(d[50719]??[0,0]).map(Math.round);
  const [cw,ch]=(d[50720]??[right-left-x,bottom-top-y]).map(Math.round);
  check([top,left,bottom,right,x,y,cw,ch].every(Number.isInteger) && left>=0 && top>=0 && x>=0 && y>=0 &&
    cw>1 && ch>1 && left+x+cw<=right && top+y+ch<=bottom && right<=w && bottom<=h,'Invalid DNG crop');
  const offsets=d[324]??d[273], sizes=d[324]?d[325]:d[279];
  const tw=d[324]?d[322]?.[0]:w, th=d[324]?d[323]?.[0]:Math.min(h,d[278]?.[0]??h);
  check(Number.isInteger(tw)&&Number.isInteger(th)&&tw>0&&th>0&&tw<=65536&&th<=65536);
  const across=Math.ceil(w/tw), down=Math.ceil(h/th);
  check(offsets && sizes && offsets.length===across*down && sizes.length===offsets.length &&
    across*down*tw*th*channels<=128000000,'Invalid DNG tile grid');
  const data=new Uint16Array(w*h*channels);
  const table=d[50712];
  let budget=limit;
  for(let j=0;j<offsets.length;j++) {
    const ox=j%across*tw, oy=Math.floor(j/across)*th, rows=d[324]?th:Math.min(th,h-oy);
    check((budget-=sizes[j])>=0 && Number.isSafeInteger(offsets[j]) && Number.isSafeInteger(sizes[j]));
    const bytes=await read(offsets[j],sizes[j]);
    const write=(u,v,value)=>{
      if(ox*channels+u>=w*channels || oy+v>=h) return;
      if(table) check(value<table.length,'Missing linearization entry');
      data[((oy+v)*w+ox)*channels+u]=table?table[value]:value;
    };
    if(compression===7) lossless(bytes,tw*channels,rows,write);
    else unpack(bytes,info.le,bits,tw*channels,rows,write);
  }
  const levels=d[50714]??[0], black=levels.reduce((a,b)=>a+b)/levels.length;
  const white=d[50717]?.[0]??2**bits-1;
  check(white>black && black>=0 && white<=65535,'Invalid DNG levels');
  return {...meta,...colours({...info.pages[0],...d}),pattern,data,activeArea:[left+x,top+y,cw,ch],
    white,black,frames:1,iso:0,focalLengthMm:0,lensModel:null,profile:null,toneSupported:false,pictureStyle:0};
}

export async function processDNG(operation,input,options={}) {
  const raw=await mosaic(input);
  if(operation==='dngRaw') return raw;
  return developMosaic(raw,operation,options);
}
export async function developMosaic(raw,operation,options={}) {
  const {developCells,developRaw}=await import('./develop.js');
  const opt={look:'natural',...options};
  if(operation==='dngRGB'||operation==='cr2RGB') return developRaw(raw,opt);
  const edge=options.maxEdge??1600;
  check(Number.isInteger(edge)&&edge>0&&edge<=8192);
  const [x,y,w,h]=raw.activeArea, step=2*Math.ceil(Math.max(w,h)/(2*edge));
  if(raw.linear) {
    const stride=Math.ceil(Math.max(w,h)/edge);
    const width=Math.ceil(w/stride),height=Math.ceil(h/stride);
    const data=new Uint16Array(width*height*3);
    let pos=0;
    for(let v=0;v<h;v+=stride)for(let u=0;u<w;u+=stride) {
      const k=3*((y+v)*raw.width+x+u);
      data[pos++]=raw.data[k];data[pos++]=raw.data[k+1];data[pos++]=raw.data[k+2];
    }
    const rgb=developRaw({...raw,width,height,data,activeArea:[0,0,width,height]},opt);
    const {data:source,...metadata}=raw;
    rgb.metadata=metadata;
    return rgb;
  }
  const cols=Math.ceil((w-1)/step), rows=Math.ceil((h-1)/step);
  const cells=new Uint16Array(cols*rows*4);
  let j=0;
  for(let v=0;v<h-1;v+=step)for(let u=0;u<w-1;u+=step) {
    const k=(y+v)*raw.width+x+u;
    cells[j++]=raw.data[k]; cells[j++]=raw.data[k+1];
    cells[j++]=raw.data[k+raw.width]; cells[j++]=raw.data[k+raw.width+1];
  }
  return developCells({...raw,data:cells},cols,rows,opt);
}
