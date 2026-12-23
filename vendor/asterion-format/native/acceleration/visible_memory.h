#ifndef ASTERION_VISIBLE_ACCELERATOR_MEMORY_H
#define ASTERION_VISIBLE_ACCELERATOR_MEMORY_H
#include "asterion_accel.h"
#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <limits>
#include <new>
#include <utility>
#include <cstring>
#include <memory>
#include <mutex>

namespace ast {
// Host-visible Vulkan allocations and QNN client/cache buffers have a real
// cross-thread lifetime even when a caller abandons publication. Driver-
// internal allocations remain opaque and are not represented by this counter.
struct VisibleDispatch;
using AcquireBytes = int(*)(void*,uint64_t);
using ReleaseBytes = void(*)(void*,uint64_t);
struct VisibleState {
    std::mutex mutex;
    uint64_t bytes=0;
    void* owner=nullptr;
    AcquireBytes acquire=nullptr;
    ReleaseBytes release=nullptr;
    std::array<VisibleDispatch*,64> active{};
};
inline VisibleState& visible_state(){
    // A vendor callback can release its final retained buffer after a
    // requesting thread has exited. The counter outlives thread-local caches.
    static VisibleState* state=new VisibleState();
    return *state;
}
inline bool bind_visible_process(void* owner,AcquireBytes acquire,ReleaseBytes release){
    if(!owner||!acquire||!release)return false;
    auto& state=visible_state();std::lock_guard<std::mutex> lock(state.mutex);
    // Never adopt existing allocations or an already admitted unmetered call.
    if(state.owner||state.bytes||std::any_of(state.active.begin(),state.active.end(),[](auto p){return p!=nullptr;}))return false;
    state.owner=owner;state.acquire=acquire;state.release=release;return true;
}
struct VisibleDispatch {
    uint64_t ceiling=0,peak=0;
    size_t slot=64;
    AstReceiptV1* receipt;
    explicit VisibleDispatch(AstReceiptV1* output):receipt(output){}
    VisibleDispatch(const VisibleDispatch&)=delete;
    VisibleDispatch& operator=(const VisibleDispatch&)=delete;
    bool enter(uint64_t maximum){
        auto& state=visible_state();std::lock_guard<std::mutex> lock(state.mutex);
        if(slot<state.active.size()||state.bytes>maximum)return false;
        for(size_t i=0;i<state.active.size();++i)if(!state.active[i]){
            ceiling=maximum;peak=state.bytes;slot=i;state.active[i]=this;return true;
        }
        return false;
    }
    ~VisibleDispatch(){
        if(slot>=64)return;
        auto& state=visible_state();std::lock_guard<std::mutex> lock(state.mutex);
        if(receipt)receipt->allocated_bytes=std::max(receipt->allocated_bytes,peak);
        state.active[slot]=nullptr;
    }
};
inline bool reserve_visible(uint64_t bytes,uint64_t maximum){
    auto& state=visible_state();std::lock_guard<std::mutex> lock(state.mutex);
    for(const auto* call:state.active)if(call)maximum=std::min(maximum,call->ceiling);
    if(bytes>maximum||state.bytes>maximum-bytes)return false;
    if(bytes&&state.acquire&&!state.acquire(state.owner,bytes))return false;
    state.bytes+=bytes;
    for(auto* call:state.active)if(call)call->peak=std::max(call->peak,state.bytes);
    return true;
}
inline void release_visible(uint64_t bytes){
    if(bytes==0)return;
    auto& state=visible_state();std::lock_guard<std::mutex> lock(state.mutex);
    // Do not lower the counter on an impossible underflow.
    if(bytes<=state.bytes){state.bytes-=bytes;if(state.release)state.release(state.owner,bytes);}
}
// Vulkan's host allocation callback supplies the actual byte extent and
// alignment. Account the backing allocation including header and alignment
// padding. Failed reallocations leave the old live bytes and contents intact.
struct HostBlock{void* raw;size_t extent;size_t payload;};
inline void* allocate_host_block(size_t size,size_t alignment){
    if(!size||!alignment||(alignment&(alignment-1)))return nullptr;
    alignment=std::max(alignment,alignof(HostBlock));
    constexpr auto max=std::numeric_limits<size_t>::max();
    if(alignment-1>max-sizeof(HostBlock)||size>max-sizeof(HostBlock)-(alignment-1))return nullptr;
    const auto extent=size+sizeof(HostBlock)+(alignment-1);
    if(!reserve_visible(extent,UINT64_MAX))return nullptr;
    void* raw=std::malloc(extent);
    if(!raw){release_visible(extent);return nullptr;}
    auto* out=static_cast<uint8_t*>(raw)+sizeof(HostBlock);
    auto space=extent-sizeof(HostBlock);void* aligned=out;
    if(!std::align(alignment,size,aligned,space)){std::free(raw);release_visible(extent);return nullptr;}
    new(static_cast<uint8_t*>(aligned)-sizeof(HostBlock)) HostBlock{raw,extent,size};
    return aligned;
}
inline HostBlock* host_block(void* pointer){
    return reinterpret_cast<HostBlock*>(static_cast<uint8_t*>(pointer)-sizeof(HostBlock));
}
inline void free_host_block(void* pointer){
    if(!pointer)return;
    const auto previous=*host_block(pointer);
    std::free(previous.raw);release_visible(previous.extent);
}
inline void* reallocate_host_block(void* pointer,size_t size,size_t alignment){
    if(!pointer)return allocate_host_block(size,alignment);
    if(!size){free_host_block(pointer);return nullptr;}
    auto* next=allocate_host_block(size,alignment);
    if(next){std::memcpy(next,pointer,std::min(size,host_block(pointer)->payload));free_host_block(pointer);}
    return next;
}
template<class T> struct HostAllocator{
    using value_type=T;
    HostAllocator() noexcept=default;
    template<class U> HostAllocator(const HostAllocator<U>&) noexcept {}
    T* allocate(size_t count){
        if(count>SIZE_MAX/sizeof(T))throw std::bad_alloc();
        if(count==0)count=1;
        auto* result=static_cast<T*>(allocate_host_block(count*sizeof(T),alignof(T)));
        if(!result)throw std::bad_alloc();
        return result;
    }
    void deallocate(T* pointer,size_t) noexcept {free_host_block(pointer);}
    template<class U> bool operator==(const HostAllocator<U>&)const noexcept{return true;}
    template<class U> bool operator!=(const HostAllocator<U>&)const noexcept{return false;}
};
template<class T> struct HostDelete{
    void operator()(T* object)const noexcept{
        if(object){object->~T();HostAllocator<T>{}.deallocate(object,1);}
    }
};
template<class T,class... Args> auto make_host_unique(Args&&... args){
    T* block=HostAllocator<T>{}.allocate(1);
    try{return std::unique_ptr<T,HostDelete<T>>(new(block) T(std::forward<Args>(args)...));}
    catch(...){HostAllocator<T>{}.deallocate(block,1);throw;}
}
class VisibleAllocation {
    uint64_t held=0;
public:
    VisibleAllocation()=default;
    VisibleAllocation(VisibleAllocation&& other) noexcept:held(other.held){other.held=0;}
    VisibleAllocation(const VisibleAllocation&)=delete;
    VisibleAllocation& operator=(const VisibleAllocation&)=delete;
    bool reserve(uint64_t bytes,uint64_t maximum){
        if(held||!reserve_visible(bytes,maximum))return false;
        held=bytes;return true;
    }
    void reset(){release_visible(held);held=0;}
    void swap(VisibleAllocation& other) noexcept {std::swap(held,other.held);}
    ~VisibleAllocation(){reset();}
};
class ImportedCache {
    VisibleAllocation held;
    std::unique_ptr<uint8_t[]> bytes;
    size_t length=0;
public:
    const uint8_t* data()const{return bytes.get();}
    size_t size()const{return length;}
    void clear(){bytes.reset();length=0;held.reset();}
    int replace(const void* input,uint64_t extent){
        static constexpr uint64_t cache_limit=64ull<<20;
        if(extent>cache_limit||extent>SIZE_MAX||(!input&&extent))return AST_LIMIT;
        if(extent==0){clear();return AST_OK;}
        // Old and candidate bytes coexist until allocation and copying both
        // succeed. A denied replacement cannot destroy the admitted cache.
        // Destroy the retired buffer before releasing its reservation.
        VisibleAllocation next_held;
        // Keep the existing 64 MiB retained limit after replacement; the
        // active dispatch and process grants still see the true overlap.
        if(!next_held.reserve(extent,cache_limit+length))return AST_LIMIT;
        std::unique_ptr<uint8_t[]> next_bytes(new uint8_t[static_cast<size_t>(extent)]);
        std::memcpy(next_bytes.get(),input,static_cast<size_t>(extent));
        bytes.swap(next_bytes);held.swap(next_held);
        length=static_cast<size_t>(extent);
        return AST_OK;
    }
};
}
#endif
