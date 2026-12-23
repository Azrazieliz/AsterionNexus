#!/data/data/com.termux/files/usr/bin/bash
# Standalone Samsung/Termux Vulkan FP32 cooperative-matrix readiness probe v2 (static layouts). No Asterion code or datasets.
set -eu
for t in clang++ glslc vulkaninfo mktemp timeout; do
  command -v "$t" >/dev/null || { echo "Missing tool: $t"; exit 1; }
done
D=$(mktemp -d "$HOME/ast-vk-probe.XXXXXX")
trap 'rm -rf -- "$D"' EXIT
cd "$D"
thermals() {
  echo "=== TEMPERATURES (raw milli-C when exposed) ==="
  for z in /sys/class/thermal/thermal_zone*; do
    [ -r "$z/type" ] && [ -r "$z/temp" ] || continue
    typ=$(cat "$z/type" 2>/dev/null) || continue
    case "$typ" in *cpu*|*gpu*|*nsph*|*qmx*|*ddr*|*battery*)
      val=$(cat "$z/temp" 2>/dev/null) || continue
      printf '%s %s\n' "$typ" "$val";; esac
  done
}
echo "=== DEVICE AND TOOLCHAIN ==="
getprop ro.soc.model; getprop ro.build.version.sdk; getconf PAGESIZE
clang++ --version; glslc --version
for p in clang llvm ndk-sysroot shaderc vulkan-tools vulkan-headers vulkan-loader-android; do
  dpkg-query -W -f='${Package} ${Version} ${Architecture}\n' "$p" 2>/dev/null || true
done
echo "=== MEMORY BEFORE ==="
grep -E 'MemTotal|MemAvailable|SwapTotal|SwapFree' /proc/meminfo
thermals
cat > training.comp <<'GLSL'
#version 450
layout(local_size_x=16,local_size_y=16) in;
layout(set=0,binding=0,std430) buffer A {float a[];};
layout(set=0,binding=1,std430) readonly buffer B {float b[];};
layout(set=0,binding=2,std430) buffer C {float c[];};
layout(set=0,binding=3,std430) buffer D {float d[];};
layout(push_constant) uniform Params {uint n; uint mode; float bc1; float bc2;} p;
shared float aa[16][16]; shared float bb[16][16];
void main(){
 uint x=gl_LocalInvocationID.x,y=gl_LocalInvocationID.y;
 uint r=gl_GlobalInvocationID.y,j=gl_GlobalInvocationID.x,n=p.n;
 uint i=r*n+j;
 if(p.mode==3u){
   float g=b[i],m=0.9*c[i]+0.1*g,v=0.999*d[i]+0.001*g*g;
   a[i]=a[i]*(1.0-0.0001*0.01)-0.0001*(m/p.bc1)/(sqrt(v/p.bc2)+1e-8);
   c[i]=m;d[i]=v;return;
 }
 float sum=0.0;
 for(uint k=0;k<n;k+=16u){
   aa[y][x]=p.mode==2u?a[(k+x)*n+r]:a[r*n+k+x];
   bb[y][x]=p.mode==1u?b[j*n+k+y]:b[(k+y)*n+j];
   barrier();
   for(uint t=0;t<16u;t++)sum+=aa[y][t]*bb[t][x];
   barrier();
 }
 c[i]=sum;
}
GLSL
cat > cooperative.comp <<'GLSL'
#version 460
#extension GL_KHR_memory_scope_semantics : require
#extension GL_KHR_cooperative_matrix : require
#pragma use_vulkan_memory_model
layout(local_size_x=64,local_size_y=1) in;
layout(set=0,binding=0,std430) coherent readonly buffer A {float a[];};
layout(set=0,binding=1,std430) coherent readonly buffer B {float b[];};
layout(set=0,binding=2,std430) coherent buffer C {float c[];};
layout(push_constant) uniform Params {uint n; uint mode; float bc1; float bc2;} p;
void main(){
 uint r=gl_WorkGroupID.y*64u,j=gl_WorkGroupID.x*64u,n=p.n;
 coopmat<float,gl_ScopeSubgroup,64,8,gl_MatrixUseA> ma;
 coopmat<float,gl_ScopeSubgroup,8,64,gl_MatrixUseB> mb;
 coopmat<float,gl_ScopeSubgroup,64,64,gl_MatrixUseAccumulator> acc=coopmat<float,gl_ScopeSubgroup,64,64,gl_MatrixUseAccumulator>(0.0);
 for(uint k=0;k<n;k+=8u){
#if MODE == 2
  coopMatLoad(ma,a,k*n+r,n,gl_CooperativeMatrixLayoutColumnMajor);
#else
  coopMatLoad(ma,a,r*n+k,n,gl_CooperativeMatrixLayoutRowMajor);
#endif
#if MODE == 1
  coopMatLoad(mb,b,j*n+k,n,gl_CooperativeMatrixLayoutColumnMajor);
#else
  coopMatLoad(mb,b,k*n+j,n,gl_CooperativeMatrixLayoutRowMajor);
#endif
  acc=coopMatMulAdd(ma,mb,acc);
 }
 coopMatStore(acc,c,r*n+j,n,gl_CooperativeMatrixLayoutRowMajor);
}
GLSL
cat > probe.cpp <<'CPP'
#include <vulkan/vulkan.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <vector>
#include <sys/resource.h>
using Clock=std::chrono::steady_clock;
#define OK(e) do{VkResult rc=(e);if(rc!=VK_SUCCESS){fprintf(stderr,"Vulkan error %d: %s\n",int(rc),#e);exit(2);}}while(0)
struct Buf{VkBuffer b{};VkDeviceMemory m{};float *p{};};
struct Push{uint32_t n,mode;float bc1,bc2;};
int main(int argc,char**argv){
 const uint32_t N=1024;const size_t count=size_t(N)*N;const VkDeviceSize bytes=count*sizeof(float);
 const double sustained=argc>1?std::clamp(atof(argv[1]),0.0,120.0):0.0;
 VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};app.pApplicationName="Standalone tensor probe";app.apiVersion=VK_API_VERSION_1_2;
 VkInstanceCreateInfo ici{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};ici.pApplicationInfo=&app;VkInstance instance;OK(vkCreateInstance(&ici,nullptr,&instance));
 uint32_t np=0;OK(vkEnumeratePhysicalDevices(instance,&np,nullptr));if(!np)return 3;
 std::vector<VkPhysicalDevice> phys(np);OK(vkEnumeratePhysicalDevices(instance,&np,phys.data()));
 VkPhysicalDevice pd=VK_NULL_HANDLE;uint32_t qf=0;VkPhysicalDeviceProperties props{};
 for(auto p:phys){VkPhysicalDeviceProperties pr;vkGetPhysicalDeviceProperties(p,&pr);if(pr.vendorID!=0x5143||pr.deviceType==VK_PHYSICAL_DEVICE_TYPE_CPU)continue;
  uint32_t nq=0;vkGetPhysicalDeviceQueueFamilyProperties(p,&nq,nullptr);std::vector<VkQueueFamilyProperties> qs(nq);vkGetPhysicalDeviceQueueFamilyProperties(p,&nq,qs.data());
  for(uint32_t q=0;q<nq;q++)if(qs[q].queueCount&&(qs[q].queueFlags&VK_QUEUE_COMPUTE_BIT)){pd=p;qf=q;props=pr;break;}if(pd)break;}
 if(!pd){fprintf(stderr,"No Qualcomm GPU compute queue; no CPU fallback.\n");return 3;}
 printf("GPU=%s vendor=%04x device=%08x queue=%u matrix=%ux%u\n",props.deviceName,props.vendorID,props.deviceID,qf,N,N);
 uint32_t ne=0;OK(vkEnumerateDeviceExtensionProperties(pd,nullptr,&ne,nullptr));std::vector<VkExtensionProperties> ex(ne);OK(vkEnumerateDeviceExtensionProperties(pd,nullptr,&ne,ex.data()));
#ifdef VK_KHR_cooperative_matrix
 bool coop=false;for(auto &e:ex)if(!strcmp(e.extensionName,VK_KHR_COOPERATIVE_MATRIX_EXTENSION_NAME))coop=true;
 auto getcm=reinterpret_cast<PFN_vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR>(vkGetInstanceProcAddr(instance,"vkGetPhysicalDeviceCooperativeMatrixPropertiesKHR"));
 if(coop&&getcm){uint32_t nc=0;VkResult r=getcm(pd,&nc,nullptr);printf("cooperative_matrix_formats=%u status=%d\n",nc,int(r));
  if(r==VK_SUCCESS&&nc&&nc<10000){std::vector<VkCooperativeMatrixPropertiesKHR> cm(nc);for(auto &c:cm)c.sType=VK_STRUCTURE_TYPE_COOPERATIVE_MATRIX_PROPERTIES_KHR;r=getcm(pd,&nc,cm.data());
   if(r==VK_SUCCESS||r==VK_INCOMPLETE)for(uint32_t i=0;i<nc;i++){auto &c=cm[i];printf("CM M=%u N=%u K=%u A=%d B=%d C=%d R=%d scope=%d sat=%u\n",c.MSize,c.NSize,c.KSize,int(c.AType),int(c.BType),int(c.CType),int(c.ResultType),int(c.scope),c.saturatingAccumulation);}}
 }else printf("cooperative_matrix_query_unavailable\n");
#endif
 float priority=1;VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};qi.queueFamilyIndex=qf;qi.queueCount=1;qi.pQueuePriorities=&priority;
 VkPhysicalDeviceCooperativeMatrixFeaturesKHR cmf{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_COOPERATIVE_MATRIX_FEATURES_KHR};
 VkPhysicalDeviceVulkanMemoryModelFeatures mmf{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_MEMORY_MODEL_FEATURES};
 VkPhysicalDeviceFeatures2 f2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2};f2.pNext=&cmf;cmf.pNext=&mmf;vkGetPhysicalDeviceFeatures2(pd,&f2);
 if(!coop||!getcm||!cmf.cooperativeMatrix||!mmf.vulkanMemoryModel){fprintf(stderr,"Required cooperative matrix or Vulkan memory model unavailable.\n");return 8;}
 uint32_t nfmt=0;OK(getcm(pd,&nfmt,nullptr));std::vector<VkCooperativeMatrixPropertiesKHR> fmts(nfmt);for(auto& x:fmts)x.sType=VK_STRUCTURE_TYPE_COOPERATIVE_MATRIX_PROPERTIES_KHR;OK(getcm(pd,&nfmt,fmts.data()));bool format_ok=false;
 for(auto& x:fmts)if(x.MSize==64&&x.NSize==64&&x.KSize==8&&x.scope==VK_SCOPE_SUBGROUP_KHR&&x.AType==VK_COMPONENT_TYPE_FLOAT32_KHR&&x.BType==VK_COMPONENT_TYPE_FLOAT32_KHR&&x.CType==VK_COMPONENT_TYPE_FLOAT32_KHR&&x.ResultType==VK_COMPONENT_TYPE_FLOAT32_KHR&&!x.saturatingAccumulation)format_ok=true;
 VkPhysicalDeviceSubgroupProperties sg{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES};VkPhysicalDeviceProperties2 p2{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2};p2.pNext=&sg;vkGetPhysicalDeviceProperties2(pd,&p2);
 if(!format_ok||sg.subgroupSize!=64){fprintf(stderr,"Exact FP32 cooperative matrix format or subgroup unavailable.\n");return 8;}
 const char* extension=VK_KHR_COOPERATIVE_MATRIX_EXTENSION_NAME;cmf.cooperativeMatrixRobustBufferAccess=VK_FALSE;mmf.vulkanMemoryModelAvailabilityVisibilityChains=VK_FALSE;
 VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};di.pNext=&cmf;di.enabledExtensionCount=1;di.ppEnabledExtensionNames=&extension;di.queueCreateInfoCount=1;di.pQueueCreateInfos=&qi;VkDevice dev;OK(vkCreateDevice(pd,&di,nullptr,&dev));VkQueue queue;vkGetDeviceQueue(dev,qf,0,&queue);
 VkPhysicalDeviceMemoryProperties mp;vkGetPhysicalDeviceMemoryProperties(pd,&mp);std::vector<Buf> buf(8);
 for(auto &b:buf){VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};bi.size=bytes;bi.usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;bi.sharingMode=VK_SHARING_MODE_EXCLUSIVE;OK(vkCreateBuffer(dev,&bi,nullptr,&b.b));VkMemoryRequirements mr;vkGetBufferMemoryRequirements(dev,b.b,&mr);int ix=-1;
  for(uint32_t i=0;i<mp.memoryTypeCount;i++)if((mr.memoryTypeBits&(1u<<i))&&(mp.memoryTypes[i].propertyFlags&(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT))==(VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)){ix=i;if(mp.memoryTypes[i].propertyFlags&VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT)break;}
  if(ix<0){fprintf(stderr,"No coherent mapped buffer type; probe stops.\n");return 4;}VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};ai.allocationSize=mr.size;ai.memoryTypeIndex=uint32_t(ix);OK(vkAllocateMemory(dev,&ai,nullptr,&b.m));OK(vkBindBufferMemory(dev,b.b,b.m,0));void* ptr=nullptr;OK(vkMapMemory(dev,b.m,0,bytes,0,&ptr));b.p=static_cast<float*>(ptr);std::fill_n(b.p,count,0.0f);}
 printf("Mapped tensor buffers=%llu MiB (explicit, excludes driver allocations)\n",(unsigned long long)(buf.size()*bytes/1048576));
 // buffers: X,W,G,Y,dX,dW,m,v
 for(size_t i=0;i<count;i++){buf[0].p[i]=float(int((i*17+3)%101)-50)/100.0f;buf[1].p[i]=float(int((i*31+7)%97)-48)/100.0f;buf[2].p[i]=float(int((i*19+5)%89)-44)/100.0f;}
 std::array<VkDescriptorSetLayoutBinding,4> bindings{};for(uint32_t i=0;i<4;i++){bindings[i].binding=i;bindings[i].descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;bindings[i].descriptorCount=1;bindings[i].stageFlags=VK_SHADER_STAGE_COMPUTE_BIT;}
 VkDescriptorSetLayoutCreateInfo li{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};li.bindingCount=4;li.pBindings=bindings.data();VkDescriptorSetLayout layout;OK(vkCreateDescriptorSetLayout(dev,&li,nullptr,&layout));
 VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof(Push)};VkPipelineLayoutCreateInfo pi{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};pi.setLayoutCount=1;pi.pSetLayouts=&layout;pi.pushConstantRangeCount=1;pi.pPushConstantRanges=&range;VkPipelineLayout pl;OK(vkCreatePipelineLayout(dev,&pi,nullptr,&pl));
 std::ifstream f("training.spv",std::ios::binary|std::ios::ate);auto sz=f.tellg();if(sz<=0||sz%4)return 5;std::vector<uint32_t> code(size_t(sz)/4);f.seekg(0);f.read(reinterpret_cast<char*>(code.data()),sz);if(!f)return 5;
 VkShaderModuleCreateInfo si{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};si.codeSize=code.size()*4;si.pCode=code.data();VkShaderModule sm;OK(vkCreateShaderModule(dev,&si,nullptr,&sm));
 VkComputePipelineCreateInfo ci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};ci.layout=pl;ci.stage.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;ci.stage.stage=VK_SHADER_STAGE_COMPUTE_BIT;ci.stage.module=sm;ci.stage.pName="main";VkPipeline pipeline;OK(vkCreateComputePipelines(dev,VK_NULL_HANDLE,1,&ci,nullptr,&pipeline));
 std::array<VkShaderModule,3> csm{};std::array<VkPipeline,3> cpipeline{};
 bool pipeline_ok=true;
 for(unsigned mode=0;mode<3;mode++){
  const char* names[]={"cooperative0.spv","cooperative1.spv","cooperative2.spv"};
  std::ifstream cf(names[mode],std::ios::binary|std::ios::ate);auto csz=cf.tellg();if(csz<=0||csz%4)return 5;std::vector<uint32_t> ccode(size_t(csz)/4);cf.seekg(0);cf.read(reinterpret_cast<char*>(ccode.data()),csz);if(!cf)return 5;
  si.codeSize=ccode.size()*4;si.pCode=ccode.data();OK(vkCreateShaderModule(dev,&si,nullptr,&csm[mode]));ci.stage.module=csm[mode];
  printf("Creating cooperative pipeline: mode=%u static_layout\n",mode);fflush(stdout);
  VkResult r=vkCreateComputePipelines(dev,VK_NULL_HANDLE,1,&ci,nullptr,&cpipeline[mode]);
  printf("Cooperative pipeline mode=%u status=%d\n",mode,int(r));fflush(stdout);
  if(r!=VK_SUCCESS){pipeline_ok=false;cpipeline[mode]=VK_NULL_HANDLE;}
 }
 if(!pipeline_ok){fprintf(stderr,"RESULT=FAIL (one or more static-layout cooperative pipelines rejected; no cooperative timing claimed)\n");return 2;}
 VkDescriptorPoolSize ps{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,4};VkDescriptorPoolCreateInfo dpi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};dpi.maxSets=1;dpi.poolSizeCount=1;dpi.pPoolSizes=&ps;VkDescriptorPool pool;OK(vkCreateDescriptorPool(dev,&dpi,nullptr,&pool));VkDescriptorSetAllocateInfo da{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};da.descriptorPool=pool;da.descriptorSetCount=1;da.pSetLayouts=&layout;VkDescriptorSet set;OK(vkAllocateDescriptorSets(dev,&da,&set));
 VkCommandPoolCreateInfo cpi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};cpi.queueFamilyIndex=qf;cpi.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;VkCommandPool cp;OK(vkCreateCommandPool(dev,&cpi,nullptr,&cp));VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};ca.commandPool=cp;ca.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;ca.commandBufferCount=1;VkCommandBuffer cb;OK(vkAllocateCommandBuffers(dev,&ca,&cb));
 VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};VkFence fence;OK(vkCreateFence(dev,&fi,nullptr,&fence));
 const std::array<std::array<int,4>,4> ids={{{0,1,3,7},{2,1,4,7},{0,2,5,7},{1,5,6,7}}};
 unsigned step=0;
 auto run=[&](uint32_t mode){
  std::array<VkDescriptorBufferInfo,4> db{};std::array<VkWriteDescriptorSet,4> wr{};
  for(uint32_t i=0;i<4;i++){db[i]={buf[ids[mode][i]].b,0,bytes};wr[i].sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;wr[i].dstSet=set;wr[i].dstBinding=i;wr[i].descriptorCount=1;wr[i].descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;wr[i].pBufferInfo=&db[i];}vkUpdateDescriptorSets(dev,4,wr.data(),0,nullptr);
  Push p{N,mode,1,1};if(mode==3){++step;p.bc1=float(1-std::pow(0.9,double(step)));p.bc2=float(1-std::pow(0.999,double(step)));}
  OK(vkResetCommandBuffer(cb,0));VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};OK(vkBeginCommandBuffer(cb,&begin));vkCmdBindPipeline(cb,VK_PIPELINE_BIND_POINT_COMPUTE,mode==3?pipeline:cpipeline[mode]);vkCmdBindDescriptorSets(cb,VK_PIPELINE_BIND_POINT_COMPUTE,pl,0,1,&set,0,nullptr);vkCmdPushConstants(cb,pl,VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof(p),&p);vkCmdDispatch(cb,mode==3?N/16:N/64,mode==3?N/16:N/64,1);
  VkMemoryBarrier bar{VK_STRUCTURE_TYPE_MEMORY_BARRIER};bar.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT;bar.dstAccessMask=VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_HOST_READ_BIT;vkCmdPipelineBarrier(cb,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_HOST_BIT,0,1,&bar,0,nullptr,0,nullptr);OK(vkEndCommandBuffer(cb));
  VkSubmitInfo sub{VK_STRUCTURE_TYPE_SUBMIT_INFO};sub.commandBufferCount=1;sub.pCommandBuffers=&cb;OK(vkResetFences(dev,1,&fence));auto t=Clock::now();OK(vkQueueSubmit(queue,1,&sub,fence));OK(vkWaitForFences(dev,1,&fence,VK_TRUE,30000000000ULL));return std::chrono::duration<double>(Clock::now()-t).count();};
 const char* names[]={"forward_XW","backward_dX","backward_dW","AdamW_update"};bool valid=true;
 // Independent double reference checks of 128 dispersed elements per matrix.
 for(uint32_t mode=0;mode<3;mode++){
  run(mode);double total=0;for(int j=0;j<5;j++)total+=run(mode);double maxerr=0;unsigned bad=0;
  for(unsigned j=0;j<128;j++){uint32_t r=(j*71+13)%N,c=(j*193+7)%N;double z=0;for(uint32_t k=0;k<N;k++){
   double a=mode==2?buf[0].p[size_t(k)*N+r]:buf[ids[mode][0]].p[size_t(r)*N+k];double b=mode==1?buf[1].p[size_t(c)*N+k]:buf[ids[mode][1]].p[size_t(k)*N+c];z+=a*b;}
   double actual=buf[ids[mode][2]].p[size_t(r)*N+c],err=std::abs(actual-z);maxerr=std::max(maxerr,err);if(!std::isfinite(actual)||err>0.001+0.001*std::abs(z))bad++;}
  printf("%s mean_ms=%.3f GFLOP/s=%.2f sampled_max_abs_error=%.6g failed=%u/128\n",names[mode],total*200,2.0*N*N*N*5/total/1e9,maxerr,bad);valid&=bad==0;
 }
 // Verify all updated weights and both moment tensors against double reference.
 std::vector<float> original(buf[1].p,buf[1].p+count);double elapsed=run(3);unsigned bad=0;double worst=0;
 for(size_t i=0;i<count;i++){double g=buf[5].p[i],m=0.1*g,v=0.001*g*g;double w=double(original[i])*(1-1e-6)-0.0001*g/(std::abs(g)+1e-8);double e=std::max({std::abs(buf[1].p[i]-w),std::abs(buf[6].p[i]-m),std::abs(buf[7].p[i]-v)});worst=std::max(worst,e);if(!std::isfinite(buf[1].p[i])||!std::isfinite(buf[6].p[i])||!std::isfinite(buf[7].p[i])||!std::isfinite(e)||e>1e-5+1e-5*std::max({std::abs(w),std::abs(m),std::abs(v)}))bad++;}
 printf("AdamW_update single_dispatch_ms=%.3f Mparam/s=%.2f max_abs_error=%.6g failed=%u/%zu\n",elapsed*1000,count/elapsed/1e6,worst,bad,count);valid&=bad==0;
 if(valid&&sustained>0){auto epoch=[](){return std::chrono::duration<double>(std::chrono::system_clock::now().time_since_epoch()).count();};auto begin=Clock::now();double span=0,early=0,late=0,window_epoch=epoch();auto window=begin;uint64_t steps=0,window_steps=0;
 printf("GPU_SUSTAINED_BEGIN epoch=%.3f target_seconds=%.1f\n",window_epoch,sustained);fflush(stdout);
 while(std::chrono::duration<double>(Clock::now()-begin).count()<sustained){double t=0;for(uint32_t mode=0;mode<4;mode++)t+=run(mode);if(steps==0)early=t;late=t;span+=t;steps++;window_steps++;
   double w=std::chrono::duration<double>(Clock::now()-window).count();if(w>=10){printf("GPU_WINDOW begin_epoch=%.3f end_epoch=%.3f wall_s=%.3f steps=%llu steps_s=%.2f\n",window_epoch,epoch(),w,(unsigned long long)window_steps,window_steps/w);fflush(stdout);window=Clock::now();window_epoch=epoch();window_steps=0;}}
 if(window_steps){double w=std::chrono::duration<double>(Clock::now()-window).count();printf("GPU_WINDOW begin_epoch=%.3f end_epoch=%.3f wall_s=%.3f steps=%llu steps_s=%.2f\n",window_epoch,epoch(),w,(unsigned long long)window_steps,window_steps/w);}printf("GPU_SUSTAINED_END epoch=%.3f\n",epoch());
 printf("sustained steps=%llu wall_seconds=%.2f dispatch_seconds=%.2f first_step_ms=%.3f last_step_ms=%.3f\n",(unsigned long long)steps,std::chrono::duration<double>(Clock::now()-begin).count(),span,early*1000,late*1000);}
 rusage ru{};if(!getrusage(RUSAGE_SELF,&ru))printf("peak_process_RSS_KiB=%ld\n",ru.ru_maxrss);
 printf("RESULT=%s (standalone FP32 cooperative matmul and ordinary AdamW; not Asterion training qualification)\n",valid?"PASS":"FAIL");
 vkDestroyFence(dev,fence,nullptr);vkDestroyCommandPool(dev,cp,nullptr);vkDestroyDescriptorPool(dev,pool,nullptr);for(unsigned i=0;i<3;i++){vkDestroyPipeline(dev,cpipeline[i],nullptr);vkDestroyShaderModule(dev,csm[i],nullptr);}vkDestroyPipeline(dev,pipeline,nullptr);vkDestroyShaderModule(dev,sm,nullptr);vkDestroyPipelineLayout(dev,pl,nullptr);vkDestroyDescriptorSetLayout(dev,layout,nullptr);for(auto &b:buf){vkUnmapMemory(dev,b.m);vkDestroyBuffer(dev,b.b,nullptr);vkFreeMemory(dev,b.m,nullptr);}vkDestroyDevice(dev,nullptr);vkDestroyInstance(instance,nullptr);return valid?0:6;
}
CPP
echo '=== COMPILATION (standalone, temporary) ==='
glslc --target-env=vulkan1.1 -O training.comp -o training.spv
for mode in 0 1 2; do
  glslc --target-env=vulkan1.2 -O -DMODE="$mode" cooperative.comp -o "cooperative${mode}.spv"
  if command -v spirv-val >/dev/null; then spirv-val --target-env vulkan1.2 "cooperative${mode}.spv"; fi
done
clang++ -O3 -std=c++17 probe.cpp -o probe -lvulkan
echo '=== ACTUAL GPU DISPATCH ==='
status=0
timeout 180 ./probe "${1:-0}" || status=$?
echo "Probe exit status: $status"
echo "=== MEMORY AFTER ==="
grep -E 'MemTotal|MemAvailable|SwapTotal|SwapFree' /proc/meminfo
thermals
exit "$status"
