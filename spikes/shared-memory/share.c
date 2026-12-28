// Can the GPU read memory that was allocated for the NPU, in place and at full speed?
#define CL_TARGET_OPENCL_VERSION 300
#include <CL/cl.h>
#include <CL/cl_ext.h>
#ifndef CL_MEM_DMABUF_HOST_PTR_QCOM
#define CL_MEM_DMABUF_HOST_PTR_QCOM 0x411D
typedef struct { cl_mem_ext_host_ptr ext_host_ptr; int dmabuf_filedesc; void *dmabuf_hostptr; } cl_mem_dmabuf_host_ptr;
#endif
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define N (512u*1024*1024)
#define OK(e) do { cl_int r_=(e); if(r_){printf("line %d: OpenCL error %d\n",__LINE__,r_);return 1;} } while(0)
static const char *src=
"__kernel void rd(__global const uint4*a,__global uint*o){size_t l=get_local_id(0),b=get_group_id(0);uint4 s=0;"
"for(uint i=0;i<256;i++)s^=a[(b*256+i)*128+l];uint x=s.x^s.y^s.z^s.w;if(x==0x12345678u)atomic_inc(o);atomic_xor(o+1,x);}"
"__kernel void wr(__global uint*a){a[get_global_id(0)]=(uint)get_global_id(0)*3u+1u;}";
static cl_context c; static cl_command_queue q; static cl_kernel rd,wr; static cl_mem o;
static double bw(cl_mem m,cl_uint*x){double best=0;for(int i=0;i<6;i++){cl_uint z[2]={0,0};clEnqueueWriteBuffer(q,o,1,0,8,z,0,0,0);
 clSetKernelArg(rd,0,sizeof m,&m);clSetKernelArg(rd,1,sizeof o,&o);size_t g=N/4096,l=128;cl_event e;
 if(clEnqueueNDRangeKernel(q,rd,1,0,&g,&l,0,0,&e))return -1;clFinish(q);cl_ulong a,b;
 clGetEventProfilingInfo(e,CL_PROFILING_COMMAND_START,8,&a,0);clGetEventProfilingInfo(e,CL_PROFILING_COMMAND_END,8,&b,0);
 clEnqueueReadBuffer(q,o,1,0,8,z,0,0,0);*x=z[1];double g_=N/(double)(b-a);if(g_>best)best=g_;}return best;}
int main(){
 void*h=dlopen("libcdsprpc.so",RTLD_NOW);if(!h){printf("no libcdsprpc: %s\n",dlerror());return 1;}
 void*(*al)(int,uint32_t,int)=dlsym(h,"rpcmem_alloc");int(*fd)(void*)=dlsym(h,"rpcmem_to_fd");void(*fr)(void*)=dlsym(h,"rpcmem_free");void(*in)(void)=dlsym(h,"rpcmem_init");if(in)in();
 cl_platform_id p;cl_device_id d;cl_int e;OK(clGetPlatformIDs(1,&p,0));OK(clGetDeviceIDs(p,CL_DEVICE_TYPE_GPU,1,&d,0));
 c=clCreateContext(0,1,&d,0,0,&e);OK(e);q=clCreateCommandQueue(c,d,CL_QUEUE_PROFILING_ENABLE,&e);OK(e);
 cl_program g=clCreateProgramWithSource(c,1,&src,0,&e);OK(e);OK(clBuildProgram(g,1,&d,"-cl-std=CL3.0",0,0));
 rd=clCreateKernel(g,"rd",&e);OK(e);wr=clCreateKernel(g,"wr",&e);OK(e);o=clCreateBuffer(c,CL_MEM_READ_WRITE,8,0,&e);OK(e);
 cl_uint pad=0,page=0;clGetDeviceInfo(d,CL_DEVICE_EXT_MEM_PADDING_IN_BYTES_QCOM,4,&pad,0);clGetDeviceInfo(d,CL_DEVICE_PAGE_SIZE_QCOM,4,&page,0);printf("padding %u page %u\n",pad,page);
 uint32_t*npu=al(25,1,N+pad);if(!npu){printf("rpcmem_alloc failed\n");return 1;}
 uint32_t want=0;for(uint32_t i=0;i<N/4;i++){npu[i]=i*2654435761u;want^=npu[i];}
 cl_uint x;cl_mem own=clCreateBuffer(c,CL_MEM_READ_WRITE,N,0,&e);OK(e);OK(clEnqueueWriteBuffer(q,own,1,0,N,npu,0,0,0));
 double b=bw(own,&x);printf("GPU's own memory: %.1f GB/s, data %s\n",b,x==want?"correct":"WRONG");
 int pol[]={CL_MEM_HOST_IOCOHERENT_QCOM,CL_MEM_HOST_WRITEBACK_QCOM,CL_MEM_HOST_UNCACHED_QCOM};const char*nm[]={"io-coherent","write-back","uncached"};
 for(int i=0;i<3;i++){
  cl_mem_dmabuf_host_ptr hp;memset(&hp,0,sizeof hp);hp.ext_host_ptr.allocation_type=CL_MEM_DMABUF_HOST_PTR_QCOM;hp.ext_host_ptr.host_cache_policy=pol[i];hp.dmabuf_filedesc=fd(npu);hp.dmabuf_hostptr=npu;
  cl_mem m=clCreateBuffer(c,CL_MEM_USE_HOST_PTR|CL_MEM_EXT_HOST_PTR_QCOM|CL_MEM_READ_WRITE,N,&hp,&e);
  if(e){printf("NPU memory (%s): import error %d\n",nm[i],e);continue;}
  b=bw(m,&x);printf("NPU memory (%s): %.1f GB/s, data %s\n",nm[i],b,x==want?"correct":"WRONG");
  if(i==0){size_t n=1<<20;uint32_t keep=npu[7];clSetKernelArg(wr,0,sizeof m,&m);OK(clEnqueueNDRangeKernel(q,wr,1,0,&n,0,0,0,0));clFinish(q);
   printf("GPU write seen by CPU without a copy: %s\n",npu[7]==22&&npu[1000]==3001?"yes":"no");for(uint32_t k=0;k<n;k++)npu[k]=k*2654435761u;(void)keep;}
  clReleaseMemObject(m);clFinish(q);}
 fr(npu);return 0;}
