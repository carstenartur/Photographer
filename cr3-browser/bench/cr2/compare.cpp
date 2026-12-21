#include <libraw/libraw.h>
#include <chrono>
#include <cstdio>
#include <fstream>
#include <string>
int main(int argc,char **argv) {
    if(argc!=3) return 1;
    const bool rgb=std::string(argv[2])=="rgb";
    std::ifstream status("/proc/self/status");
    for(std::string line;std::getline(status,line);)
        if(line.rfind("VmRSS:",0)==0) printf("%d\n",std::stoi(line.substr(6)));
    for(int i=0;i<4;i++) {
        const auto start=std::chrono::steady_clock::now();
        LibRaw raw;
        if(raw.open_file(argv[1]) || raw.unpack() || !raw.imgdata.rawdata.raw_image) return 2;
        unsigned sample=raw.imgdata.rawdata.raw_image[0];
        libraw_processed_image_t *out=nullptr;
        if(rgb) {
            auto &p=raw.imgdata.params;
            p.output_bps=16;
            p.user_qual=0;
            p.use_camera_wb=1;
            p.no_auto_bright=1;
            p.gamm[0]=p.gamm[1]=1;
            p.user_flip=0;
            if(raw.dcraw_process()) return 3;
            out=raw.dcraw_make_mem_image();
            if(!out || out->bits!=16 || out->colors!=3) return 4;
            sample=out->data[0];
        }
        const auto elapsed=std::chrono::steady_clock::now()-start;
        printf("%.3f %u\n",std::chrono::duration<double,std::milli>(elapsed).count(),sample);
        if(out) LibRaw::dcraw_clear_mem(out);
    }
}
