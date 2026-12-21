// Run separately from timing. P6 stores the Java raster in big-endian RGB order.
import {readFileSync} from 'node:fs';
import {decodeCR3File} from '../target/npm/node.js';

const [input,path,workers] = process.argv.slice(2);
const {width,height,data,corrected,toned} = await decodeCR3File(input,{workers:Number(workers)});
const ppm = readFileSync(path);
const header = Buffer.from('P6\n'+width+' '+height+'\n65535\n');
if (!ppm.subarray(0,header.length).equals(header) || ppm.length !== header.length+2*data.length)
  throw Error('Expected matching RGB16 dimensions');
const max = [0,0,0];
let square = 0, shadow = 0, bright = 0, darkCount = 0, lightCount = 0;
let edges = 0, chroma = 0, different = 0;
const error = i => ppm.readUInt16BE(header.length+2*i)-data[i];
for (let i=0;i<data.length;i+=3) {
  const green = error(i+1);
  chroma += Math.abs(error(i)-green)+Math.abs(error(i+2)-green);
  const peak = Math.max(data[i],data[i+1],data[i+2]);
  for (let c=0;c<3;c++) {
    const d = error(i+c);
    max[c] = Math.max(max[c],Math.abs(d));
    square += d*d;
    if (d) different++;
    if (peak < 6554) { shadow += d*d; darkCount++; }
    if (peak >= 58982) { bright += d*d; lightCount++; }
    if (i%(3*width)) edges += Math.abs(d-error(i+c-3));
  }
}
const mse = square/data.length;
console.log(JSON.stringify({input,width,height,corrected,toned,max,different,mse,
  psnrDb:mse ? 10*Math.log10(65535**2/mse) : 'infinite',
  shadowRmse:darkCount ? Math.sqrt(shadow/darkCount) : null,
  highlightRmse:lightCount ? Math.sqrt(bright/lightCount) : null,
  chromaMae:chroma/(2*width*height),gradientMae:edges/(3*(width-1)*height)}));
