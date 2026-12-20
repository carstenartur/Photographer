export function sample(bits=16,le=true,compression=1,payload) {
  const b=new ArrayBuffer(42000), v=new DataView(b);
  const u16=(p,x)=>v.setUint16(p,x,le), u32=(p,x)=>v.setUint32(p,x,le);
  const data=new Uint8Array(b);
  const bytes=payload??new Uint8Array(Math.ceil(bits*2/8)*2);
  if (!payload) for(let j=0;j<4;j++) {
    if(bits===16) new DataView(bytes.buffer).setUint16(j*2,j+1,le);
    else for(let k=0;k<bits;k++) {
      const bit=(j%2)*bits+k;
      bytes[(j>>1)*Math.ceil(bits*2/8)+(bit>>3)]|=(((j+1)>>(bits-1-k))&1)<<(7-bit%8);
    }
  }
  function dir(p,entries) {
    u16(p,entries.length);
    for(const [tag,type,value] of entries) {
      u16(p+2,tag);u16(p+4,type);u32(p+6,Array.isArray(value)?value.length:1);
      if(Array.isArray(value))data.set(value,p+10);
      else (type===3?u16:u32)(p+10,value);
      p+=12;
    }
  }
  u16(0,le?0x4949:0x4d4d);u16(2,42);u32(4,8);
  dir(8,[[50706,1,[1,4,0,0]],[330,4,128],[513,4,20000],[514,4,4]]);
  dir(128,[[256,4,2],[257,4,2],[258,3,bits],[259,3,compression],[262,3,32803],
    [273,4,40000],[279,4,bytes.length],[33421,3,2],[33422,1,[0,1,1,2]]]);
  u32(128+2+7*12+4,2);u16(128+2+7*12+10,2);
  data.set([255,216,255,217],20000);data.set(bytes,40000);
  return b;
}
export function linear() {
  const b=sample(), v=new DataView(b), data=new Uint8Array(b);
  const u16=(p,x)=>v.setUint16(p,x,true), u32=(p,x)=>v.setUint32(p,x,true);
  function entry(i,tag,count,value) {
    const p=130+12*i;
    u16(p,tag); u16(p+2,3); u32(p+4,count);
    if(count<=2) u16(p+8,value); else u32(p+8,value);
  }
  entry(2,258,3,300);entry(4,262,1,34892);entry(6,279,1,24);
  entry(7,277,1,3);entry(8,50712,12,320);
  for(let i=0;i<3;i++) u16(300+i*2,16);
  for(let i=0;i<12;i++) {u16(320+i*2,i*20);u16(40000+i*2,i);}
  return b;
}

export function lossless(mode) {
    return Uint8Array.of(255,216,255,195,0,11,12,0,2,0,2,1,1,17,0,
      255,196,0,20,0,1,...new Uint8Array(15),0,
      255,218,0,8,1,1,0,mode,0,0,15,255,217);
}
