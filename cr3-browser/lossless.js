// Lossless Huffman JPEG (SOF3), one interleaved scan per DNG strip or tile.
// Keep only two decoded rows for the spatial predictors.
function requireJPEG(ok) {
  if (!ok) throw Error('Unsupported or damaged DNG lossless JPEG');
}
export function lossless(bytes,width,height,write) {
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
        const levels=[];
        for(let i=0;i<16;i++) {
          const count=counts[i];
          requireJPEG(code+count<=2**(i+1) && last+count<=256);
          levels.push({limit:code+count,offset:last-code});
          for(let k=0;k<count;k++) {
            const symbol=byte();
            requireJPEG(symbol<=16);
            tree[last++]=symbol;
          }
          code=(code+count)*2;
        }
        tables[id]={levels,symbols:tree};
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
  function delta(table) {
    let code=0;
    for(const {limit,offset} of table.levels) {
      code=code*2+take(1);
      if(code>=limit) continue;
      const n=table.symbols[code+offset];
      if(n===0) return 0;
      if(n===16) return -32768;
      const d=take(n);
      return d<2**(n-1)?d+1-(1<<n):d;
    }
    throw Error('Invalid JPEG difference code');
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
