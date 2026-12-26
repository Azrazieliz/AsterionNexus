// Qualcomm-owned ABI, Asterion-owned graph and parameters. This translation
// unit uses the shipped QAIRT headers; it never duplicates their layout.
#include "asterion_accel.h"
#include "visible_memory.h"
#include <QnnInterface.h>
#include <QnnOpDef.h>
#include <HTP/QnnHtpCommon.h>
#include <dlfcn.h>
#include <array>
#include <algorithm>
#include <climits>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstring>
#include <cstdlib>
#include <memory>
#include <iterator>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>
#include <unistd.h>
#include <pthread.h>
namespace ast {
uint64_t nanos();uint32_t thermal_status();bool dsp_initialized();void submitted(uint64_t);void completed(uint64_t);
#ifdef ASTERION_PHONE_QUALIFICATION_FIXTURES
bool fixture_point(uint32_t);
#endif
struct QFailure:std::runtime_error {int code;QFailure(int c,const char*m):runtime_error(m),code(c){}};
static void qcheck(Qnn_ErrorHandle_t status,const char*where){if(status!=QNN_SUCCESS)throw QFailure(AST_UNSUPPORTED,where);}
// Forward primitives and explicit FP16 matrix / same-shape product adjoints.
// This backend is not an autodifferentiator or optimizer.
static const char*operation(uint32_t op){switch(op){
    case AST_ADD:return QNN_OP_ELEMENT_WISE_ADD;case AST_SUB:return QNN_OP_ELEMENT_WISE_SUBTRACT;
    case AST_MUL:return QNN_OP_ELEMENT_WISE_MULTIPLY;case AST_DIV:return QNN_OP_ELEMENT_WISE_DIVIDE;
    case AST_RELU:return QNN_OP_RELU;case AST_SIGMOID:case AST_SILU:return QNN_OP_SIGMOID;
    case AST_TANH:return QNN_OP_TANH;
#ifdef QNN_OP_ELEMENT_WISE_EXP
    case AST_EXP:return QNN_OP_ELEMENT_WISE_EXP;
#endif
#ifdef QNN_OP_ELEMENT_WISE_LOG
    case AST_LOG:return QNN_OP_ELEMENT_WISE_LOG;
#endif
#ifdef QNN_OP_ELEMENT_WISE_SQUARE_ROOT
    case AST_SQRT:return QNN_OP_ELEMENT_WISE_SQUARE_ROOT;
#endif
    case AST_LINEAR:case AST_MATMUL:return QNN_OP_MAT_MUL;default:throw QFailure(AST_UNSUPPORTED,"owned operation has no exact QNN lowering");}}
struct Runtime {
    void*library=nullptr;void*rpc_library=nullptr;QNN_INTERFACE_VER_TYPE api=QNN_INTERFACE_VER_TYPE_INIT;
    Qnn_BackendHandle_t backend=nullptr;Qnn_DeviceHandle_t device=nullptr;
    void release(){if(device&&api.deviceFree)api.deviceFree(device);if(backend&&api.backendFree)api.backendFree(backend);if(library)dlclose(library);if(rpc_library)dlclose(rpc_library);device=nullptr;backend=nullptr;rpc_library=nullptr;library=nullptr;}
    Runtime(){try{
        if(!dsp_initialized())throw QFailure(AST_UNAVAILABLE,"initialize the Android host DSP asset directory before HTP use");
        rpc_library=dlopen("libcdsprpc.so",RTLD_NOW|RTLD_LOCAL);if(!rpc_library)throw QFailure(AST_UNAVAILABLE,"public FastRPC libcdsprpc.so unavailable in host namespace; check merged manifest");
        library=dlopen("libQnnHtp.so",RTLD_NOW|RTLD_LOCAL);if(!library)throw QFailure(AST_UNAVAILABLE,"libQnnHtp.so is not available in the Android native library namespace");
        using Providers=Qnn_ErrorHandle_t(*)(const QnnInterface_t***,uint32_t*);
        auto get=reinterpret_cast<Providers>(dlsym(library,"QnnInterface_getProviders"));if(!get)throw QFailure(AST_UNAVAILABLE,"QNN provider entrypoint unavailable");
        const QnnInterface_t**providers=nullptr;uint32_t count=0;qcheck(get(&providers,&count),"QnnInterface_getProviders");bool selected=false;
        // QNN explicitly permits NULL for a single-backend library. Here the
        // only loaded library is libQnnHtp.so, so that documented case retains
        // the HTP identity; no CPU library is loaded or probed.
        for(uint32_t i=0;i<count;++i){auto*p=providers[i];if(p&&(p->backendId==QNN_BACKEND_ID_HTP||p->backendId==QNN_BACKEND_ID_NULL)&&p->apiVersion.coreApiVersion.major==QNN_API_VERSION_MAJOR&&p->apiVersion.coreApiVersion.minor>=QNN_API_VERSION_MINOR){api=p->QNN_INTERFACE_VER_NAME;selected=true;break;}}
        if(!selected)throw QFailure(AST_UNAVAILABLE,"no ABI-compatible HTP provider; CPU/reference providers are refused");
        if(!api.backendCreate||!api.backendFree||!api.deviceCreate||!api.deviceFree||!api.contextCreate||!api.contextFree||!api.graphExecute||!api.graphCreate||!api.graphAddNode||!api.graphFinalize||!api.tensorCreateGraphTensor||!api.backendValidateOpConfig)throw QFailure(AST_UNAVAILABLE,"required actual HTP entrypoints unavailable");
        qcheck(api.backendCreate(nullptr,nullptr,&backend),"QNN HTP backendCreate");qcheck(api.deviceCreate(nullptr,nullptr,&device),"QNN HTP deviceCreate");
    }catch(...){release();throw;}}
    ~Runtime(){release();}
};
struct Shared {
    void*data=nullptr;uint64_t size=0;std::unique_ptr<uint8_t[]> raw;
    Shared()=default;Shared(const Shared&)=delete;Shared&operator=(const Shared&)=delete;
    ~Shared()=default;
    void allocate(std::shared_ptr<Runtime>r,Qnn_ContextHandle_t context,Qnn_Tensor_t&t,uint64_t bytes){
        (void)r;(void)context;size=bytes;
        // rpcmem/memRegister is not independently qualified on this host. Use the
        // demonstrated RAW client buffers until a separately admitted shared-memory route exists.
        // Raw client buffers are a separately observed path, not zero-copy.
        raw.reset(new uint8_t[static_cast<size_t>(size)]);data=raw.get();t.v1.memType=QNN_TENSORMEMTYPE_RAW;t.v1.clientBuf={data,uint32_t(size)};
    }
};
struct Graph;
struct Run {std::shared_ptr<Graph>graph;VisibleAllocation worker_memory;std::mutex mutex;std::condition_variable changed;bool done=false;uint64_t complete_ns=0;Qnn_ErrorHandle_t error=QNN_SUCCESS;};
struct Graph {
    std::shared_ptr<Runtime>runtime;Qnn_ContextHandle_t context=nullptr;Qnn_GraphHandle_t graph=nullptr;Qnn_ProfileHandle_t profile=nullptr;
    std::array<Qnn_Tensor_t,4> tensors{};std::array<std::array<uint32_t,16>,4>dimensions{};std::array<std::array<char,9>,4>names{};
    VisibleAllocation residency;std::array<std::unique_ptr<Shared,HostDelete<Shared>>,4>buffers{};uint32_t inputs=0;uint64_t bytes=0;
    std::vector<uint8_t,HostAllocator<uint8_t>> key;
    Graph(std::shared_ptr<Runtime>r,VisibleAllocation&& reserved):runtime(std::move(r)),residency(std::move(reserved)){}
    ~Graph(){for(auto&b:buffers)b.reset();if(profile)runtime->api.profileFree(profile);if(context)runtime->api.contextFree(context,nullptr);}
};
static std::vector<uint8_t,HostAllocator<uint8_t>> key_for(const AstDispatchV1&r){
    std::vector<uint8_t,HostAllocator<uint8_t>>key;key.reserve(220+84*(r.input_count+1));auto add=[&](const void*p,size_t n){auto*b=static_cast<const uint8_t*>(p);key.insert(key.end(),b,b+n);};
    uint32_t version[7]={QNN_API_VERSION_MAJOR,QNN_API_VERSION_MINOR,r.precision,r.operation,r.input_count,r.stage,r.argument};add(version,sizeof(version));add(r.params,sizeof(r.params));add(r.scalars,sizeof(r.scalars));
    for(uint32_t i=0;i<=r.input_count;++i){auto&t=i==r.input_count?r.output:r.inputs[i];add(&t.rank,sizeof(t.rank));add(t.dims,sizeof(t.dims));add(&t.count,sizeof(t.count));add(&t.scale,sizeof(t.scale));add(&t.zero_point,sizeof(t.zero_point));}return key;
}
static void descriptor(Graph&g,uint32_t slot,const AstTensorV1&source,uint32_t precision,bool output){
    auto&t=g.tensors[slot];t=QNN_TENSOR_INIT;std::memcpy(g.names[slot].data(),"tensor_0",9);g.names[slot][7]=char('0'+slot);
    t.v1.id=slot+1;t.v1.name=g.names[slot].data();t.v1.type=output?QNN_TENSOR_TYPE_APP_READ:QNN_TENSOR_TYPE_APP_WRITE;
    t.v1.dataFormat=QNN_TENSOR_DATA_FORMAT_FLAT_BUFFER;t.v1.dataType=precision==AST_I8?QNN_DATATYPE_SFIXED_POINT_8:QNN_DATATYPE_FLOAT_16;
    t.v1.rank=source.rank;g.dimensions[slot].fill(1);std::copy(source.dims,source.dims+source.rank,g.dimensions[slot].begin());t.v1.dimensions=g.dimensions[slot].data();
    if(precision==AST_I8){if(!std::isfinite(source.scale)||source.scale<=0||source.zero_point<-128||source.zero_point>127)throw QFailure(AST_INVALID,"INT8 requires independently calibrated tensor ranges");
        t.v1.quantizeParams.encodingDefinition=QNN_DEFINITION_DEFINED;t.v1.quantizeParams.quantizationEncoding=QNN_QUANTIZATION_ENCODING_SCALE_OFFSET;
        t.v1.quantizeParams.scaleOffsetEncoding={source.scale,-source.zero_point};}
    t.v1.memType=QNN_TENSORMEMTYPE_RAW;t.v1.clientBuf={nullptr,0};
}
static uint16_t half(float value){ // IEEE binary16, round-to-nearest/even.
    uint32_t bits;std::memcpy(&bits,&value,4);uint32_t sign=(bits>>16)&0x8000,exp=(bits>>23)&255,mant=bits&0x7fffff;
    if(exp==255)return uint16_t(sign|0x7c00|(mant?0x200:0));int e=int(exp)-127+15;
    if(e>=31)return uint16_t(sign|0x7c00);if(e<=0){if(e< -10)return uint16_t(sign);mant|=0x800000;uint32_t shift=uint32_t(14-e),base=mant>>shift,rest=mant&((1u<<shift)-1),mid=1u<<(shift-1);return uint16_t(sign+base+(rest>mid||(rest==mid&&(base&1))));}
    uint32_t base=(uint32_t(e)<<10)|(mant>>13),rest=mant&0x1fff;return uint16_t(sign+base+(rest>0x1000||(rest==0x1000&&(base&1))));
}
static float from_half(uint16_t h){uint32_t sign=uint32_t(h&0x8000)<<16,e=(h>>10)&31,m=h&1023,bits;
    if(e==0){if(m==0)bits=sign;else{int shift=0;while(!(m&1024)){m<<=1;++shift;}m&=1023;bits=sign|(uint32_t(127-14-shift)<<23)|(m<<13);}}
    else bits=sign|((e==31?255:e+112)<<23)|(m<<13);float value;std::memcpy(&value,&bits,4);return value;}
static void copy_gate(const AstDispatchV1&r,uint64_t deadline){
    if(r.cancelled&&r.cancelled(r.cancellation))throw QFailure(AST_CANCELLED,"HTP private transfer cancelled");
    const auto heat=thermal_status();if(heat<=6&&heat>=4)throw QFailure(AST_THERMAL,"HTP private transfer under critical thermal pressure");
    if(nanos()>deadline)throw QFailure(AST_LIMIT,"HTP transfer deadline");
}
static void pack(const AstDispatchV1&r,const AstTensorV1&t,uint32_t precision,Shared&buffer,uint64_t&transferred,uint64_t deadline){
    const auto checkpoint=[&](uint64_t i,uint64_t width){if(i%65536==0){try{copy_gate(r,deadline);}catch(...){transferred+=i*width;throw;}}};
    if(precision==AST_I8){auto*bytes=static_cast<int8_t*>(buffer.data);for(uint64_t i=0;i<t.count;++i){checkpoint(i,1);double value=std::nearbyint(double(t.data[i])/t.scale)+t.zero_point;if(!std::isfinite(value)||value< -128||value>127){transferred+=i;throw QFailure(AST_UNSUPPORTED,"actual input exceeds independently calibrated INT8 range");}bytes[i]=int8_t(value);}}
    else{auto*values=static_cast<uint16_t*>(buffer.data);for(uint64_t i=0;i<t.count;++i){checkpoint(i,2);if(!std::isfinite(t.data[i])||std::abs(t.data[i])>65504){transferred+=i*2;throw QFailure(AST_UNSUPPORTED,"actual input exceeds FP16 finite range");}values[i]=half(t.data[i]);}}
    transferred+=buffer.size;
}
static void unpack(const AstDispatchV1&r,const AstTensorV1&t,uint32_t precision,const Shared&buffer,float*out,uint64_t&transferred,uint64_t deadline){
    const auto checkpoint=[&](uint64_t i,uint64_t width){if(i%65536==0){try{copy_gate(r,deadline);}catch(...){transferred+=i*width;throw;}}};
    if(precision==AST_I8){auto*bytes=static_cast<const int8_t*>(buffer.data);for(uint64_t i=0;i<t.count;++i){checkpoint(i,1);out[i]=(int32_t(bytes[i])-t.zero_point)*t.scale;}}
    else{auto*values=static_cast<const uint16_t*>(buffer.data);for(uint64_t i=0;i<t.count;++i){checkpoint(i,2);out[i]=from_half(values[i]);}}
    transferred+=buffer.size;
}
static void node(Graph&g,const char*name,const char*type,Qnn_Tensor_t*inputs,uint32_t count,Qnn_Tensor_t*output,Qnn_Param_t*params=nullptr,uint32_t param_count=0){
    Qnn_OpConfig_t config=QNN_OPCONFIG_INIT;config.v1.name=name;config.v1.packageName=QNN_OP_PACKAGE_NAME_QTI_AISW;config.v1.typeName=type;config.v1.numOfInputs=count;config.v1.inputTensors=inputs;config.v1.numOfOutputs=1;config.v1.outputTensors=output;config.v1.numOfParams=param_count;config.v1.params=params;
    qcheck(g.runtime->api.backendValidateOpConfig(g.runtime->backend,config),"QNN HTP exact operator validation");qcheck(g.runtime->api.graphAddNode(g.graph,config),"QNN HTP graphAddNode");
}
// Convert the original owned adjoint request to two mutable QNN input tensors.
 // No packed or transposed weights are retained; the current bytes are uploaded
 // for every execution, and the original phase/argument survive in the key.
static AstTensorV1 matrix_view(AstTensorV1 t,uint32_t batches,uint32_t rows,uint32_t cols,bool batched){
    if(!batches||!rows||!cols||uint64_t(rows)>UINT64_MAX/cols||
       uint64_t(rows)*cols>UINT64_MAX/batches||t.count!=uint64_t(batches)*rows*cols)
        throw QFailure(AST_INVALID,"matrix adjoint tensor extent");
    if(batched&&(t.rank!=3||t.dims[0]!=batches||t.dims[1]!=rows||t.dims[2]!=cols))
        throw QFailure(AST_INVALID,"batch matrix adjoint tensor shape");
    std::fill(std::begin(t.dims),std::end(t.dims),0u);t.rank=batched?3:2;
    if(batched){t.dims[0]=batches;t.dims[1]=rows;t.dims[2]=cols;}else{t.dims[0]=rows;t.dims[1]=cols;}
    return t;
}
static bool same_extent(const AstTensorV1&a,const AstTensorV1&b){
    return a.rank==b.rank&&a.count==b.count&&a.rank<=16&&a.rank>0&&
        std::equal(a.dims,a.dims+a.rank,b.dims);
}
static bool nonlinear_adjoint(uint32_t op){return op==AST_SILU||op==AST_SIGMOID||op==AST_TANH;}
static AstDispatchV1 lower_adjoint(const AstDispatchV1&r){
    if(r.stage!=AST_BACKWARD)return r;
    if(nonlinear_adjoint(r.operation)){
        if(r.precision!=AST_F16||r.input_count!=1||r.argument!=0||
           !same_extent(r.inputs[0],r.inputs[4])||!same_extent(r.inputs[0],r.output))
            throw QFailure(AST_UNSUPPORTED,"HTP nonlinear adjoint requires exact FP16 elementwise tensors");
        // The scalar is a real uploaded operand, not an unexplained
        // assumption about a vendor-specific fused derivative.
        static const float one=1.0f;
        AstDispatchV1 m=r;m.input_count=3;
        for(auto&t:m.inputs)t=AstTensorV1{};
        m.inputs[0]=r.inputs[0];m.inputs[1]=r.inputs[4];
        m.inputs[2].data=&one;m.inputs[2].count=1;m.inputs[2].rank=1;m.inputs[2].dims[0]=1;
        return m;
    }
    if(r.operation==AST_MUL){
        if(r.precision!=AST_F16||r.input_count!=2||r.argument>1)
            throw QFailure(AST_UNSUPPORTED,"HTP product adjoint requires two real FP16 operands");
        auto equal=[](const AstTensorV1&a,const AstTensorV1&b){
            return a.rank==b.rank&&a.count==b.count&&a.rank<=16&&
                std::equal(a.dims,a.dims+a.rank,b.dims);
        };
        // Same-shape pointwise dX=dY*Y and dY=dOut*X need no
        // independently rounded reduction. Broadcasting stays on the
        // existing reference/GPU path.
        if(!equal(r.inputs[0],r.inputs[1])||!equal(r.inputs[0],r.inputs[4])||!equal(r.inputs[0],r.output))
            throw QFailure(AST_UNSUPPORTED,"HTP product adjoint cannot broadcast or reduce");
        AstDispatchV1 m=r;m.stage=AST_FORWARD;m.input_count=2;
        for(auto&t:m.inputs)t=AstTensorV1{};
        m.inputs[0]=r.inputs[4];m.inputs[1]=r.inputs[1-r.argument];
        return m;
    }
    if(r.precision!=AST_F16||(r.input_count!=2&&!(r.operation==AST_LINEAR&&r.input_count==3))||r.argument>1||
       (r.operation!=AST_LINEAR&&r.operation!=AST_MATMUL))
        throw QFailure(AST_UNSUPPORTED,"HTP backward supports explicit FP16 two-input matrix adjoints only");
    AstDispatchV1 m=r;m.operation=AST_MATMUL;m.input_count=2;
    for(auto&t:m.inputs)t=AstTensorV1{};
    const bool batch=r.operation==AST_MATMUL;
    const uint32_t batches=batch?r.params[19]:1, rows=batch?r.params[20]:r.params[19],
        width=r.params[21], cols=batch?r.params[22]:r.params[20];
    auto x=matrix_view(r.inputs[0],batches,rows,width,batch);
    auto w=matrix_view(r.inputs[1],batches,batch?width:cols,batch?cols:width,batch);
    auto dy=matrix_view(r.inputs[4],batches,rows,cols,batch);
    m.params[0]=0;m.params[1]=0;
    if(r.argument==0){ // dX = dY W^T (batch), dY W (linear).
        m.inputs[0]=dy;m.inputs[1]=w;m.params[1]=batch?1:0;
        m.output=matrix_view(r.output,batches,rows,width,batch);
    }else if(batch){ // dW = X^T dY, independently for each batch.
        m.inputs[0]=x;m.inputs[1]=dy;m.params[0]=1;
        m.output=matrix_view(r.output,batches,width,cols,true);
    }else{ // owned linear W is [out,width]: dW = dY^T X.
        m.inputs[0]=dy;m.inputs[1]=x;m.params[0]=1;
        m.output=matrix_view(r.output,1,cols,width,false);
    }
    return m;
}
struct Driver {
    std::shared_ptr<Runtime>runtime;std::shared_ptr<Graph>current;
    std::array<std::shared_ptr<Graph>,2> retained{};
    std::weak_ptr<Run>unsettled;ImportedCache imported;
    void evict(){for(auto& graph:retained)graph.reset();current.reset();}
    void retain_current(){retained[1]=std::move(retained[0]);retained[0]=std::move(current);}
    std::shared_ptr<Graph>prepare(const AstDispatchV1&r,AstReceiptV1&receipt){
        const bool nonlinear_backward=r.stage==AST_BACKWARD&&nonlinear_adjoint(r.operation)&&r.precision==AST_F16&&r.input_count==3;
        if(!nonlinear_backward&&r.stage!=AST_FORWARD&&(r.stage!=AST_BACKWARD||r.operation!=AST_MATMUL||r.precision!=AST_F16||r.input_count!=2))throw QFailure(AST_UNSUPPORTED,"HTP has no lowering for this phase");
        if(r.precision!=AST_F16&&r.precision!=AST_I8)throw QFailure(AST_UNSUPPORTED,"HTP precision must be explicitly FP16 or calibrated INT8");
        const char*type=operation(r.operation);if(r.input_count==0||r.input_count>3)throw QFailure(AST_UNSUPPORTED,"QNN native operator arity");
        if(!nonlinear_backward&&r.operation<AST_LINEAR&&r.input_count>2)throw QFailure(AST_UNSUPPORTED,"QNN elementwise arity");
        if(r.operation<AST_LINEAR&&r.input_count==1&&r.operation<=AST_DIV)throw QFailure(AST_UNSUPPORTED,"QNN scalar operand must be an actual owned tensor");
        if(r.operation==AST_LINEAR&&r.input_count==3&&r.precision==AST_I8)throw QFailure(AST_UNSUPPORTED,"INT8 biased matrix requires separately calibrated intermediate range");
        if(auto pending=unsettled.lock()){std::lock_guard<std::mutex>lock(pending->mutex);if(!pending->done)throw QFailure(AST_UNAVAILABLE,"prior cancelled HTP operation still owns its buffers");}
        auto key=key_for(r);if(current&&current->key==key){if(current->bytes>r.maximum_bytes)throw QFailure(AST_LIMIT,"retained HTP buffers exceed the current invocation grant");++receipt.cache_hits;return current;}
        for(auto& previous:retained)if(previous&&previous->key==key){
            if(previous->bytes>r.maximum_bytes)throw QFailure(AST_LIMIT,"retained HTP graph exceeds invocation grant");
            std::swap(previous,current);++receipt.cache_hits;return current;
        }
        retain_current(); // At most three contexts; all retained client bytes keep their debit.
        // Before entering opaque graph initialization, withhold the full
        // physical client-buffer envelope, including RPC page rounding.
        const long system_page=sysconf(_SC_PAGESIZE);
        if(system_page<=0)throw QFailure(AST_UNAVAILABLE,"QNN RPC page size unavailable");
        const auto page=uint64_t(system_page);
        uint64_t bytes=0;
        for(uint32_t i=0;i<=r.input_count;++i){
            auto&t=i==r.input_count?r.output:r.inputs[i];uint64_t width=r.precision==AST_I8?1:2;
            if(t.count==0||t.count>UINT32_MAX/width)throw QFailure(AST_LIMIT,"QNN tensor byte extent");
            const auto payload=t.count*width;
            if(payload>UINT64_MAX-(page-1))throw QFailure(AST_LIMIT,"QNN shared tensor page extent");
            const auto rounded=(payload+page-1)/page*page;
            if(rounded>r.maximum_bytes||bytes>r.maximum_bytes-rounded)throw QFailure(AST_LIMIT,"QNN shared buffers exceed granted working set");
            bytes+=rounded;
        }
        if(nonlinear_backward){
            // Reserve a conservative full-size native intermediate allowance
            // in addition to the client buffers. No CPU/HTP overlap may
            // silently consume the same memory grant a second time.
            const uint64_t n=r.operation==AST_SILU?5:3;
            const uint64_t payload=r.output.count*2;
            if(payload>UINT64_MAX-(page-1))throw QFailure(AST_LIMIT,"HTP nonlinear intermediate extent");
            const uint64_t rounded=(payload+page-1)/page*page;
            if(rounded>r.maximum_bytes/n||bytes>r.maximum_bytes-rounded*n)
                throw QFailure(AST_LIMIT,"HTP native nonlinear intermediates exceed grant");
            bytes+=rounded*n;
        }
        uint64_t available=0,system_total=0;
        if(asterion_accel_system_memory_v1(&available,&system_total)==AST_OK&&bytes>available)
            throw QFailure(AST_LIMIT,"Android reports insufficient headroom for HTP client buffers");
        VisibleAllocation reserved;
        if(!reserved.reserve(bytes,r.maximum_bytes)){evict();if(!reserved.reserve(bytes,r.maximum_bytes))throw QFailure(AST_LIMIT,"combined visible Vulkan/HTP/cache residency exceeds active grant");}
        if(!runtime)runtime=std::allocate_shared<Runtime>(HostAllocator<Runtime>{});
        auto g=std::allocate_shared<Graph>(HostAllocator<Graph>{},runtime,std::move(reserved));
        g->bytes=bytes;g->key=std::move(key);g->inputs=r.input_count;
        for(uint32_t i=0;i<=r.input_count;++i)descriptor(*g,i,i==r.input_count?r.output:r.inputs[i],r.precision,i==r.input_count);
        // Linear is a batch-flattened MatMul with a transposed owned weight.
        if(r.operation==AST_LINEAR){g->tensors[0].v1.rank=2;g->dimensions[0][0]=r.params[19];g->dimensions[0][1]=r.params[21];g->tensors[r.input_count].v1.rank=2;g->dimensions[r.input_count][0]=r.params[19];g->dimensions[r.input_count][1]=r.params[20];}
        bool restored=false;
        // Cache contains graph key + exact assigned tensor IDs + QNN binary.
        if(imported.size()>32&&runtime->api.contextCreateFromBinary&&runtime->api.graphRetrieve){uint64_t header[4];std::memcpy(header,imported.data(),32);uint64_t k=header[1],binary=header[2];
            if(header[0]==0x314e4e5154534141ull&&k==g->key.size()&&k<=imported.size()-32&&binary==imported.size()-32-k&&std::memcmp(imported.data()+32,g->key.data(),g->key.size())==0){
                auto status=runtime->api.contextCreateFromBinary(runtime->backend,runtime->device,nullptr,imported.data()+32+k,binary,&g->context,nullptr);
                if(status==QNN_SUCCESS&&runtime->api.graphRetrieve(g->context,"asterion_owned",&g->graph)==QNN_SUCCESS){for(uint32_t i=0;i<=r.input_count;++i)g->tensors[i].v1.id=uint32_t((header[3]>>(i*16))&0xffff);restored=true;++receipt.cache_hits;}
                else if(g->context){runtime->api.contextFree(g->context,nullptr);g->context=nullptr;}}
            imported.clear();}
        if(!restored){qcheck(runtime->api.contextCreate(runtime->backend,runtime->device,nullptr,&g->context),"QNN HTP contextCreate");qcheck(runtime->api.graphCreate(g->context,"asterion_owned",nullptr,&g->graph),"QNN HTP graphCreate");
            for(uint32_t i=0;i<=r.input_count;++i)qcheck(runtime->api.tensorCreateGraphTensor(g->graph,&g->tensors[i]),"QNN HTP tensorCreateGraphTensor");
            const Qnn_Param_t initial_param=QNN_PARAM_INIT;
            std::array<Qnn_Param_t,2>params{initial_param,initial_param};uint32_t np=0;
            if(r.operation==AST_LINEAR||r.operation==AST_MATMUL){np=2;for(uint32_t i=0;i<2;++i){params[i].paramType=QNN_PARAMTYPE_SCALAR;params[i].name=i==0?QNN_OP_MAT_MUL_PARAM_TRANSPOSE_IN0:QNN_OP_MAT_MUL_PARAM_TRANSPOSE_IN1;params[i].scalarParam.dataType=QNN_DATATYPE_BOOL_8;params[i].scalarParam.bool8Value=r.stage==AST_BACKWARD?r.params[i]!=0:(i==1&&r.operation==AST_LINEAR);}}
            if(r.operation==AST_LINEAR&&r.input_count==3){Qnn_Tensor_t intermediate=g->tensors[3];intermediate.v1.id=5;intermediate.v1.name="matrix_before_bias";intermediate.v1.type=QNN_TENSOR_TYPE_NATIVE;qcheck(runtime->api.tensorCreateGraphTensor(g->graph,&intermediate),"QNN HTP fused intermediate");
                node(*g,"owned_matrix",type,g->tensors.data(),2,&intermediate,params.data(),np);Qnn_Tensor_t add[2]={intermediate,g->tensors[2]};node(*g,"owned_bias",QNN_OP_ELEMENT_WISE_ADD,add,2,&g->tensors[3]);}
            else if(nonlinear_backward){
                // Use normal QNN operations and native graph temporaries.
                // All actual FP16 proposals remain subject to the independent
                // f64 CPU adjoint oracle/qualification and measured routing.
                uint32_t next=5;
                auto temporary=[&](const char*name){
                    auto t=g->tensors[3];t.v1.id=next++;t.v1.name=name;t.v1.type=QNN_TENSOR_TYPE_NATIVE;
                    qcheck(runtime->api.tensorCreateGraphTensor(g->graph,&t),"QNN HTP nonlinear intermediate");return t;
                };
                auto binary=[&](const char*name,const char*op,Qnn_Tensor_t a,Qnn_Tensor_t z,Qnn_Tensor_t*out){
                    Qnn_Tensor_t operands[2]={a,z};node(*g,name,op,operands,2,out,nullptr,0);
                };
                auto gate=temporary("owned_adj_gate"),term=temporary("owned_adj_term");
                node(*g,"owned_adj_activate",type,g->tensors.data(),1,&gate,nullptr,0);
                // SiLU's type mapping is sigmoid. Derivatives:
                // sigmoid: s(1-s); tanh: 1-t²; SiLU: s(1+x(1-s)).
                if(r.operation==AST_TANH){
                    binary("owned_adj_square",QNN_OP_ELEMENT_WISE_MULTIPLY,gate,gate,&term);
                    auto derivative=temporary("owned_adj_derivative");
                    binary("owned_adj_complement",QNN_OP_ELEMENT_WISE_SUBTRACT,g->tensors[2],term,&derivative);
                    binary("owned_adj_upstream",QNN_OP_ELEMENT_WISE_MULTIPLY,g->tensors[1],derivative,&g->tensors[3]);
                }else{
                    binary("owned_adj_complement",QNN_OP_ELEMENT_WISE_SUBTRACT,g->tensors[2],gate,&term);
                    auto derivative=temporary("owned_adj_derivative");
                    if(r.operation==AST_SILU){
                        auto scaled=temporary("owned_adj_scaled"),shifted=temporary("owned_adj_shifted");
                        binary("owned_adj_input",QNN_OP_ELEMENT_WISE_MULTIPLY,g->tensors[0],term,&scaled);
                        binary("owned_adj_shift",QNN_OP_ELEMENT_WISE_ADD,g->tensors[2],scaled,&shifted);
                        binary("owned_adj_gate_product",QNN_OP_ELEMENT_WISE_MULTIPLY,gate,shifted,&derivative);
                    }else binary("owned_adj_gate_product",QNN_OP_ELEMENT_WISE_MULTIPLY,gate,term,&derivative);
                    binary("owned_adj_upstream",QNN_OP_ELEMENT_WISE_MULTIPLY,g->tensors[1],derivative,&g->tensors[3]);
                }
            }
            else if(r.operation==AST_SILU){
                if(r.input_count!=1||r.precision!=AST_F16)throw QFailure(AST_UNSUPPORTED,"HTP SiLU requires exact FP16 input");
                // One resident HTP graph: sigmoid and product share the
                // actual native intermediate without another host transfer.
                Qnn_Tensor_t intermediate=g->tensors[1];intermediate.v1.id=5;intermediate.v1.name="owned_silu_sigmoid";intermediate.v1.type=QNN_TENSOR_TYPE_NATIVE;
                qcheck(runtime->api.tensorCreateGraphTensor(g->graph,&intermediate),"QNN HTP fused SiLU intermediate");
                node(*g,"owned_silu_gate",QNN_OP_SIGMOID,g->tensors.data(),1,&intermediate,nullptr,0);
                Qnn_Tensor_t operands[2]={g->tensors[0],intermediate};
                node(*g,"owned_silu_product",QNN_OP_ELEMENT_WISE_MULTIPLY,operands,2,&g->tensors[1],nullptr,0);
            }
            else node(*g,"owned_operation",type,g->tensors.data(),r.input_count,&g->tensors[r.input_count],params.data(),np);
            qcheck(runtime->api.graphFinalize(g->graph,nullptr,nullptr),"QNN HTP graphFinalize");}
        // A cache binary is erased only after synchronous SDK import.
        // Its ownership coexists with the reserved next client arena.
        imported.clear();
        for(uint32_t i=0;i<=r.input_count;++i){g->buffers[i]=make_host_unique<Shared>();auto&t=i==r.input_count?r.output:r.inputs[i];g->buffers[i]->allocate(runtime,g->context,g->tensors[i],t.count*(r.precision==AST_I8?1:2));}
        if(runtime->api.profileCreate&&runtime->api.profileFree)runtime->api.profileCreate(runtime->backend,QNN_PROFILE_LEVEL_BASIC,&g->profile);
        current=g;return g;
    }
    int dispatch(const AstDispatchV1&r,AstReceiptV1&receipt){uint64_t start=nanos();const uint64_t deadline=r.timeout_ns>UINT64_MAX-start?UINT64_MAX:start+r.timeout_ns;copy_gate(r,deadline);auto g=prepare(r,receipt);receipt.allocated_bytes=g->bytes;receipt.prepare_ns=nanos()-start;start=nanos();
        for(uint32_t i=0;i<g->inputs;++i){pack(r,r.inputs[i],r.precision,*g->buffers[i],receipt.transfer_bytes,deadline);}receipt.upload_ns=nanos()-start;
        // Use the actually demonstrated synchronous graphExecute API.
        // A bounded, detached worker owns only the already copied graph
        // buffers; cancellation can revoke publication without freeing a
        // vendor-owned graph or leaving a pointer to the caller's tensor.
        auto run=std::allocate_shared<Run>(HostAllocator<Run>{});run->graph=g;
        constexpr size_t stack_bytes=1u<<20;
        if(!run->worker_memory.reserve(2*stack_bytes,r.maximum_bytes))throw QFailure(AST_LIMIT,"HTP worker stack and control residency");
        auto holder=make_host_unique<std::shared_ptr<Run>>(run);
        copy_gate(r,deadline);pthread_attr_t attr;
        if(pthread_attr_init(&attr)!=0)throw QFailure(AST_UNAVAILABLE,"HTP worker attributes");
        int attr_result=pthread_attr_setstacksize(&attr,stack_bytes);
        if(!attr_result)attr_result=pthread_attr_setdetachstate(&attr,PTHREAD_CREATE_DETACHED);
        if(attr_result){pthread_attr_destroy(&attr);throw QFailure(AST_UNAVAILABLE,"HTP bounded worker configuration");}
        auto execute=[](void*state)->void*{
            const std::unique_ptr<std::shared_ptr<Run>,HostDelete<std::shared_ptr<Run>>>hold(static_cast<std::shared_ptr<Run>*>(state));
            auto run=*hold;auto&graph=*run->graph;
            auto status=graph.runtime->api.graphExecute(graph.graph,graph.tensors.data(),graph.inputs,&graph.tensors[graph.inputs],1,graph.profile,nullptr);
            {std::lock_guard<std::mutex> lock(run->mutex);run->error=status;run->complete_ns=nanos();run->done=true;}
            run->changed.notify_all();return nullptr;
        };
        pthread_t worker;auto* raw=holder.release();start=nanos();
        const int launched=pthread_create(&worker,&attr,execute,raw);pthread_attr_destroy(&attr);
        if(launched){HostDelete<std::shared_ptr<Run>>{}(raw);throw QFailure(AST_UNAVAILABLE,"HTP execution worker could not start");}
        unsettled=run;submitted(start);receipt.submitted_work=r.maximum_work;
#ifdef ASTERION_PHONE_QUALIFICATION_FIXTURES
        if(fixture_point(3))throw QFailure(AST_CANCELLED,"fixture revokes promotion after actual HTP worker submission; private buffers retained");
#endif
        std::unique_lock<std::mutex>lock(run->mutex);
        while(!run->done){if(r.cancelled&&r.cancelled(r.cancellation))throw QFailure(AST_CANCELLED,"HTP result promotion revoked; pending graph retains its private buffers");auto heat=thermal_status();if(heat<=6&&heat>=4)throw QFailure(AST_THERMAL,"HTP result withheld under critical Android thermal pressure");if(nanos()>deadline)throw QFailure(AST_LIMIT,"HTP deadline; private in-flight buffers retained until worker completion");run->changed.wait_for(lock,std::chrono::milliseconds(1));}
        completed(run->complete_ns);receipt.execute_ns=run->complete_ns-start;
        if(run->error!=QNN_SUCCESS){evict();qcheck(run->error,"QNN HTP execution result");}lock.unlock();
        if(r.cancelled&&r.cancelled(r.cancellation))throw QFailure(AST_CANCELLED,"cancelled before HTP output promotion");start=nanos();unpack(r,r.output,r.precision,*g->buffers[g->inputs],r.destination,receipt.transfer_bytes,deadline);receipt.download_ns=nanos()-start;
        for(uint64_t i=0;i<r.output.count;++i)if(!std::isfinite(r.destination[i]))throw QFailure(AST_UNSUPPORTED,"HTP output outside finite precision");
        receipt.allocated_bytes=g->bytes;receipt.device_vendor=0x5143;receipt.device_id=QNN_BACKEND_ID_HTP;receipt.driver_version=QNN_API_VERSION_MAJOR*10000+QNN_API_VERSION_MINOR;
        const char*build=nullptr;if(runtime->api.backendGetBuildId&&runtime->api.backendGetBuildId(&build)==QNN_SUCCESS&&build&&std::strlen(build)<sizeof(receipt.backend_build))std::strcpy(receipt.backend_build,build);
        return AST_OK;
    }
    int read(void*bytes,uint64_t capacity,uint64_t*written){if(!current||!runtime->api.contextGetBinarySize||!runtime->api.contextGetBinary)return AST_UNAVAILABLE;if(auto pending=unsettled.lock()){std::lock_guard<std::mutex>lock(pending->mutex);if(!pending->done)return AST_UNAVAILABLE;}Qnn_ContextBinarySize_t n=0;if(runtime->api.contextGetBinarySize(current->context,&n)!=QNN_SUCCESS)return AST_UNAVAILABLE;
        uint64_t prefix=32+current->key.size();if(n>UINT64_MAX-prefix)return AST_LIMIT;*written=prefix+n;if(!bytes)return AST_OK;if(capacity<*written)return AST_LIMIT;
        uint64_t ids=0;for(uint32_t i=0;i<=current->inputs;++i){if(current->tensors[i].v1.id>65535)return AST_UNSUPPORTED;ids|=uint64_t(current->tensors[i].v1.id)<<(16*i);}
        uint64_t header[4]={0x314e4e5154534141ull,current->key.size(),n,ids};std::memcpy(bytes,header,32);std::memcpy(static_cast<uint8_t*>(bytes)+32,current->key.data(),current->key.size());Qnn_ContextBinarySize_t actual=0;
        if(runtime->api.contextGetBinary(current->context,static_cast<uint8_t*>(bytes)+prefix,n,&actual)!=QNN_SUCCESS||actual!=n)return AST_UNAVAILABLE;return AST_OK;}
};
// Serialized by the process QNN gate in driver.cpp; caches survive scoped scheduler workers.
std::unique_ptr<Driver,HostDelete<Driver>>qnn;
int qnn_dispatch(const AstDispatchV1&r,AstReceiptV1&receipt){try{if(!qnn)qnn=make_host_unique<Driver>();auto lowered=lower_adjoint(r);return qnn->dispatch(lowered,receipt);}catch(const QFailure&e){std::strncpy(receipt.diagnostic,e.what(),sizeof(receipt.diagnostic)-1);return e.code;}}
int qnn_cache_read(void*bytes,uint64_t capacity,uint64_t*written){return qnn?qnn->read(bytes,capacity,written):AST_UNAVAILABLE;}
int qnn_cache_write(const void*bytes,uint64_t n){if(!qnn)qnn=make_host_unique<Driver>();if(qnn->current)return AST_UNAVAILABLE;return qnn->imported.replace(bytes,n);}
#ifdef ASTERION_PHONE_QUALIFICATION_FIXTURES
bool qnn_fixture_idle(){return !qnn||qnn->unsettled.expired();}
#endif
void qnn_trim(){if(qnn){qnn->imported.clear();qnn->evict();qnn->runtime.reset();}}
}
