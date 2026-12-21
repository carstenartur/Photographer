import rawpy,time,sys
for i in range(4):
 t=time.perf_counter()
 with rawpy.imread(sys.argv[1]) as r:
  data=r.raw_image
  print((time.perf_counter()-t)*1000,data[0,0])
  del data
