#include <libraw/libraw.h>
#include <chrono>
#include <cstdio>
int main(int argc,char**argv){
 for(int i=0;i<5;i++){
 auto start=std::chrono::steady_clock::now();
 LibRaw raw;
 if(raw.open_file(argv[1])||raw.unpack()||!raw.imgdata.rawdata.raw_image)return 1;
 auto end=std::chrono::steady_clock::now();
 printf("%.3f %d\n",std::chrono::duration<double,std::milli>(end-start).count(),raw.imgdata.rawdata.raw_image[0]);
 }
}
