// Lossless Huffman JPEG (SOF3), one interleaved scan per DNG strip or tile.
// Keep only two decoded rows for the spatial predictors.
function requireJPEG(ok) {
  if (!ok) throw Error('Unsupported or damaged lossless JPEG');
}
export function lossless(bytes,width,height,write,slices) {
  let p=0, precision, components, predictor, shift, scan;
  const tables=[], ids=[];
  const byte=()=>{requireJPEG(p<bytes.length);return bytes[p++];};
  const word=()=>byte()*256+byte();
  requireJPEG(word()===0xffd8);
  while(!scan) {
    const marker=word(), length=word(), end=p+length-2;
    requireJPEG(length>=2 && end<=bytes.length);
    if(marker===0xffc3) {
      requireJPEG(!components);
      precision=byte();
      const h=word(),w=word();
      components=byte();
      requireJPEG(precision>=2 && precision<=16 && components>=1 && components<=4 &&
        w*components===width && h===height);
      for(let j=0;j<components;j++) {
        const id=byte();
        requireJPEG(!ids.includes(id) && byte()===17 && byte()===0);
        ids.push(id);
      }
    } else if(marker===0xffc4) {
      while(p<end) {
        const id=byte();
        requireJPEG(id<4);
        const counts=Array.from({length:16},byte);
        const tree=new Uint8Array(256);
        let last=0;
        let code=0;
        const limits=new Int32Array(16), offsets=new Int32Array(16);
        const fast=new Uint16Array(256);
        for(let i=0;i<16;i++) {
          const count=counts[i];
          requireJPEG(code+count<=2**(i+1) && last+count<=256);
          limits[i]=code+count;
          offsets[i]=last-code;
          for(let k=0;k<count;k++) {
            const symbol=byte();
            requireJPEG(symbol<=16);
            if(i<8) fast.fill(((i+1)<<8)|symbol,(code+k)<<(7-i),(code+k+1)<<(7-i));
            tree[last++]=symbol;
          }
          code=(code+count)*2;
        }
        tables[id]={limits,offsets,fast,symbols:tree};
      }
    } else if(marker===0xffda) {
      requireJPEG(byte()===components);
      scan=ids.map(id=>{
        requireJPEG(byte()===id);
        const table=byte();
        requireJPEG((table&15)===0 && tables[table>>4]);
        return tables[table>>4];
      });
      predictor=byte();
      requireJPEG(predictor>=1 && predictor<=7 && byte()===0);
      shift=byte();
      requireJPEG(shift<precision);
    } else {
      requireJPEG((marker>=0xffe0 && marker<=0xffef) || marker===0xfffe);
      p=end;
    }
    requireJPEG(p===end);
  }
  if(slices && precision===14 && predictor===1 && shift===0 && width%components===0) {
    return canonScan(bytes,p,width,height,scan,slices);
  }
  if(slices) {
    // Preserve general SOF3 predictors outside the common Canon layout.
    const {window,quick,data,count,span,last}=slices;
    if(window && window.length>bytes.length) {
      return window.read(0,window.length).then(full=>lossless(full,width,height,null,{...slices,window:null}));
    }
    const scratch=quick?new Uint16Array(width):data;
    let slice=0,col=0,row=0;
    write=(_x,_y,value)=>{
      const start=slice*span,n=slice<count?span:last;
      const out=scratch;
      out[(quick?0:row*width)+start+col]=value;
      if(++col===n) {
        if(quick) quick(out,row,start,n);
        col=0;
        if(++row===height) { row=0; slice++; }
      }
    };
  }
  let bits=0,left=0;
  function take(n) {
    while(left<n) {
      const value=byte();
      if(value===255) requireJPEG(byte()===0);
      bits=bits<<8|value;
      left+=8;
    }
    left-=n;
    return bits>>>left & ((1<<n)-1);
  }
  function category(table) {
    // Look ahead only when the next byte is entropy, never beyond EOI.
    if(left<8 && p<bytes.length && bytes[p]!==255) {
      bits=bits<<8|bytes[p++];
      left+=8;
    }
    if(left>=8) {
      const match=table.fast[(bits>>>(left-8))&255];
      if(match) {
        left-=match>>>8;
        return match&255;
      }
    }
    let code=0;
    for(let i=0;i<16;i++) {
      code=code*2+take(1);
      if(code<table.limits[i]) return table.symbols[code+table.offsets[i]];
    }
    throw Error('Invalid JPEG difference code');
  }
  function delta(table) {
    const n=category(table);
    if(n===0) return 0;
    if(n===16) return -32768;
    const d=take(n);
    return d<(1<<(n-1))?d+1-(1<<n):d;
  }
  let last=new Uint16Array(width),row=new Uint16Array(width);
  const mid=1<<(precision-shift-1);
  for(let y=0;y<height;y++) {
    for(let x=0;x<width;x++) {
      const a=row[x-components],b=last[x],c=last[x-components];
      let estimate;
      if(!y) estimate=x<components?mid:a;
      else if(x<components) estimate=b;
      else switch(predictor) {
        case 1: estimate=a;break;
        case 2: estimate=b;break;
        case 3: estimate=c;break;
        case 4: estimate=a+b-c;break;
        case 5: estimate=a+((b-c)>>1);break;
        case 6: estimate=b+((a-c)>>1);break;
        case 7: estimate=(a+b)>>1;break;
      }
      row[x]=(estimate+delta(scan[x%components]))&((mid<<1)-1);
      write(x,y,row[x]<<shift);
    }
    [last,row]=[row,last];
  }
  requireJPEG(word()===0xffd9);
}

// A nonzero entry packs a signed difference in the high bits and the
// total consumed length in the low five bits. Zero escapes to the full tree.
const PREFIX=13;
function fused(table) {
  const lut=new Int32Array(1<<PREFIX);
  for(let i=0;i<lut.length;i++) {
    for(let n=1;n<=PREFIX;n++) {
      const code=i>>>(PREFIX-n);
      if(code>=table.limits[n-1]) continue;
      const size=table.symbols[code+table.offsets[n-1]];
      if(n+size<=PREFIX) {
        const d=(i>>>(PREFIX-n-size))&((1<<size)-1);
        const delta=size && d<(1<<(size-1)) ? d+1-(1<<size) : d;
        lut[i]=(delta<<5)|(n+size);
      }
      break;
    }
  }
  return lut;
}

let compiled;
async function loadCanon() {
  const url=new URL('./dist/canon.wasm',import.meta.url);
  const bytes=url.protocol==='file:' && typeof process!=='undefined'
    ? await (await import('node:fs/promises')).readFile(url)
    : await (await fetch(url)).arrayBuffer();
  return WebAssembly.compile(bytes);
}

async function wasmScan(module,bytes,p,width,height,scan,{count,span,last,data,window,quick},tables) {
  const reserve=8*width+16;
  const output=16384+4*(scan.length<<PREFIX),input=output+2*width;
  const capacity=Math.max(524288,reserve);
  const memory=new WebAssembly.Memory({initial:Math.ceil((input+capacity)/65536)});
  const api=new WebAssembly.Instance(module,{env:{memory}}).exports;
  const heap=new Uint8Array(memory.buffer),words=new Int32Array(memory.buffer);
  const row=new Uint16Array(memory.buffer,output,width);
  words.fill(8192,1024,1028);
  scan.forEach((t,c)=>{
    const base=8192+512*c;
    words.set(t.limits,base/4);
    words.set(t.offsets,base/4+16);
    heap.set(t.symbols,base+128);
    words.set(tables[c],4096+(c<<PREFIX));
  });
  const length=window?window.length:bytes.length;
  let base=0,end=Math.min(capacity,bytes.length);
  heap.set(bytes.subarray(0,end),input);
  for(let slice=0;slice<=count;slice++) {
    const n=slice===count?last:span,start=slice*span;
    for(let y=0;y<height;y++) {
      if(p+reserve>end && base+end<length) {
        base+=p;
        end=Math.min(capacity,length-base);
        heap.set(window?await window.read(base,end):bytes.subarray(base,base+end),input);
        p=0;
      }
      p=api.segment(input+p,input+end,output+2*start,n,width,scan.length,PREFIX)-input;
      requireJPEG(p>=0);
      if(quick) quick(row,y,start,n);
      else data.set(row.subarray(start,start+n),y*width+start);
    }
  }
  requireJPEG(api.pending()<8 && p+1<end && heap[input+p]===255 && heap[input+p+1]===217);
}

// Predictor 1 refers to the previous component sample except at the
// start of a JPEG row. A sensor slice boundary does not reset prediction.
async function canonScan(bytes,p,width,height,scan,slices) {
  const {count,span,last,data,window,quick}=slices;
  const step=scan.length, mask=step-1;
  requireJPEG(step===2 || step===4);
  const tables=[];
  for(const t of scan) tables.push(tables[scan.indexOf(t)]??fused(t));
  if(slices.wasm!==false && (width*height>=65536 || slices.wasm)) {
    const module=await (compiled??=loadCanon().catch(()=>null));
    if(module) return wasmScan(module,bytes,p,width,height,scan,slices,tables);
    if(slices.wasm) throw Error('Canon WASM kernel unavailable');
  }
  const first=new Int32Array(step).fill(8192), prev=new Int32Array(step);
  let bits=0,left=0,x=0,base=0;
  // Each sample takes at most 16 code and 14 payload bits. Allow
  // byte stuffing for every byte plus lookahead across the row end.
  const reserve=8*width+16;
  const row=quick?new Uint16Array(width):data;
  for(let slice=0;slice<=count;slice++) {
    const n=slice===count?last:span;
    for(let y=0;y<height;y++) {
      if(window && p+reserve>bytes.length && base+bytes.length<window.length) {
        base+=p;
        bytes=await window.read(base,Math.min(window.length-base,Math.max(524288,reserve)));
        p=0;
      }
      const start=(quick?0:y*width)+slice*span;
      for(let pos=start;pos<start+n;pos++) {
        const c=x&mask;
        if(left<PREFIX) {
          if(p+1<bytes.length && bytes[p]!==255 && bytes[p+1]!==255) {
            bits=(bits<<16)|(bytes[p]<<8)|bytes[p+1];
            p+=2;
            left+=16;
          } else while(left<=16 && p<bytes.length) {
            const v=bytes[p];
            if(v===255 && bytes[p+1]!==0) break;
            p+=1+(v===255);
            bits=bits<<8|v;
            left+=8;
          }
        }
        const entry=left>=PREFIX?tables[c][(bits>>>(left-PREFIX))&((1<<PREFIX)-1)]:0;
        let delta=entry>>5;
        if(entry) left-=entry&31;
        else {
          const table=scan[c];
          let code=0,len=0;
          do {
            if(!left) {
              requireJPEG(p<bytes.length);
              bits=bytes[p++];
              if(bits===255) requireJPEG(bytes[p++]===0);
              left=8;
            }
            requireJPEG(len<16);
            code=code*2+((bits>>>--left)&1);
          } while(code>=table.limits[len++]);
          const size=table.symbols[code+table.offsets[len-1]];
          requireJPEG(size<=14);
          while(left<size) {
            requireJPEG(p<bytes.length);
            const v=bytes[p++];
            if(v===255) requireJPEG(bytes[p++]===0);
            bits=bits<<8|v;
            left+=8;
          }
          left-=size;
          const d=(bits>>>left)&((1<<size)-1);
          delta=size && d<(1<<(size-1))?d+1-(1<<size):d;
        }
        const value=((x<step?first[c]:prev[c])+delta)&16383;
        if(x<step) first[c]=value;
        prev[c]=row[pos]=value;
        if(++x===width) x=0;
      }
      if(quick) quick(row,y,start,n);
    }
  }
  requireJPEG(left<8 && bytes[p]===255 && bytes[p+1]===217);
}
