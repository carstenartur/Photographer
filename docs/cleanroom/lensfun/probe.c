#include <lensfun/lensfun.h>
#include <stdio.h>
int main(int argc,char **argv){
 lfDatabase *db=lf_db_new();
 if(lf_db_load_file(db, argv[1])) return 1;
 const lfLens *lens=lf_db_get_lenses(db)[0];
 for(int f=24;f<=48;f+=6){
 lfModifier *m=lf_modifier_new(lens,1,6744,4500);
 int flags=lf_modifier_initialize(m,lens,LF_PF_F32,f,4,10,1,LF_RECTILINEAR,11,0);
 if(flags!=11) return 2;
 for(int i=0;i<=4;i++){
 float x=3371.5f+i*825,y=2249.5f+i*550, p[6],v[3]={1,1,1};
 lf_modifier_apply_subpixel_geometry_distortion(m,x,y,1,1,p);
 lf_modifier_apply_color_modification(m,v,x,y,1,1,LF_CR_3(RED,GREEN,BLUE),12);
 printf("%d %.1f %.1f",f,x,y);
 for(int j=0;j<6;j++) printf(" %.6f",p[j]);
 printf(" %.7f\n",v[0]);
 }
 lf_modifier_destroy(m);
 }
 lf_db_destroy(db);
}
