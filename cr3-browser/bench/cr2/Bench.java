import java.io.File;
import javax.imageio.ImageIO;
import com.photographer.focusstack.dng.imageio.Cr2Decoder;
class Bench {
 public static void main(String[] args)throws Exception {
 for(int i=0;i<4;i++){
 long t=System.nanoTime();
 try(var s=ImageIO.createImageInputStream(new File(args[0]))){
 var data=new Cr2Decoder(s).mosaic();
 System.out.println((System.nanoTime()-t)/1e6+" "+data[0]);}
 }}
}
