// Canon SOF3 predictor 1. One private instance per scan. Offsets in lossless.js.
// The bit reservoir and predictor state survive byte windows and vertical slices.
let bits:i32=0, left:i32=0, x:i32=0;
export function pending():i32 { return left; }
export function segment(p:i32,end:i32,out:i32,n:i32,width:i32,channels:i32,prefix:i32):i32 {
  const mask=(1<<prefix)-1;
  for(let i=0;i<n;++i) {
    const c=x&(channels-1);
    if(left<prefix) {
      if(p+1<end && load<u8>(p)!=255 && load<u8>(p+1)!=255) {
        bits=(bits<<16)|(<i32>load<u8>(p)<<8)|load<u8>(p+1);
        p+=2;
        left+=16;
      } else {
        while(left<=16 && p<end) {
          const v=<i32>load<u8>(p);
          if(v==255 && (p+1>=end || load<u8>(p+1)!=0)) break;
          p+=1+<i32>(v==255);
          bits=(bits<<8)|v;
          left+=8;
        }
      }
    }
    const index=(c<<prefix)|((bits>>>(left-prefix))&mask);
    const entry=left>=prefix?load<i32>(16384+4*index):0;
    let delta=entry>>5;
    if(entry!=0) left-=entry&31;
    else {
      const tree=8192+512*c;
      let code=0,len=0;
      do {
        if(len==16) return -1;
        if(left==0) {
          if(p>=end) return -1;
          bits=load<u8>(p++);
          if(bits==255 && (p>=end || load<u8>(p++)!=0)) return -1;
          left=8;
        }
        code=2*code+((bits>>>--left)&1);
      } while(code>=load<i32>(tree+4*len++));
      const size=<i32>load<u8>(tree+128+code+load<i32>(tree+64+4*(len-1)));
      if(size>14) return -1;
      while(left<size) {
        if(p>=end) return -1;
        const v=<i32>load<u8>(p++);
        if(v==255 && (p>=end || load<u8>(p++)!=0)) return -1;
        bits=(bits<<8)|v;
        left+=8;
      }
      left-=size;
      const d=(bits>>>left)&((1<<size)-1);
      delta=size>0 && d<(1<<(size-1))?d+1-(1<<size):d;
    }
    const prev=4096+4*c;
    const value=(load<i32>(x<channels?prev:prev+16)+delta)&16383;
    if(x<channels) store<i32>(prev,value);
    store<i32>(prev+16,value);
    store<u16>(out+2*i,<u16>value);
    if(++x==width) x=0;
  }
  return p;
}
