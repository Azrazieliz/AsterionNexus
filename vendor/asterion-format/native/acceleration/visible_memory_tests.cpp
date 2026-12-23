// Future source-only fixture. No driver device, vendor library, or product execution
// is needed to exercise the shared host-visible residency policy.
#include "visible_memory.h"
#include <cassert>

struct ProcessFixture { uint64_t held=0;uint64_t maximum=512; };
static int claim(void* raw,uint64_t bytes){
    auto& p=*static_cast<ProcessFixture*>(raw);
    if(bytes>p.maximum-p.held)return 0;
    p.held+=bytes;return 1;
}
static void release(void* raw,uint64_t bytes){
    auto& p=*static_cast<ProcessFixture*>(raw);assert(bytes<=p.held);p.held-=bytes;
}
int main(){
    ast::VisibleAllocation cached;
    assert(cached.reserve(30,100));
    AstReceiptV1 low_receipt{},high_receipt{};
    {
        ast::VisibleDispatch low(&low_receipt),high(&high_receipt);
        assert(low.enter(70));assert(high.enter(100));
        ast::VisibleAllocation scratch;
        assert(!scratch.reserve(41,100)); // stricter live call still owns the ceiling
        assert(scratch.reserve(40,100));
    }
    assert(low_receipt.allocated_bytes==70 && high_receipt.allocated_bytes==70);
    cached.reset();

    {
    // Simulate cancellation: result was withheld, but the callback retains
    // real client memory independently of the cache and synchronous call.
    auto in_flight=std::make_shared<ast::VisibleAllocation>();
    assert(in_flight->reserve(80,100));
    auto callback=in_flight;in_flight.reset();
    AstReceiptV1 cancelled_receipt{};
    ast::VisibleDispatch next(&cancelled_receipt);
    assert(!next.enter(70));
    callback.reset();
    assert(next.enter(70));
    ast::ImportedCache cache;
    uint8_t bytes[64]{};
    assert(cache.replace(bytes,sizeof(bytes))==AST_OK);
    ast::VisibleAllocation output;
    assert(!output.reserve(7,70));
    cache.clear();assert(output.reserve(7,70));
    }
    static ProcessFixture p;
    {
        ast::VisibleAllocation already;
        assert(already.reserve(8,512));
        assert(!ast::bind_visible_process(&p,claim,release));
    }
    assert(ast::bind_visible_process(&p,claim,release));
    {
        ast::ImportedCache cache;
        uint8_t stable[64]{},replacement[48]{};
        std::memset(stable,0xa5,sizeof(stable));
        std::memset(replacement,0x4c,sizeof(replacement));
        assert(cache.replace(stable,sizeof(stable))==AST_OK);
        p.maximum=96; // each cache alone fits; replacing while both live does not
        assert(cache.replace(replacement,sizeof(replacement))==AST_LIMIT);
        assert(cache.size()==sizeof(stable) && std::memcmp(cache.data(),stable,sizeof(stable))==0);
        assert(p.held==sizeof(stable));
        p.maximum=128;
        assert(cache.replace(replacement,sizeof(replacement))==AST_OK);
        assert(cache.size()==sizeof(replacement) && std::memcmp(cache.data(),replacement,sizeof(replacement))==0);
        assert(p.held==sizeof(replacement));
        assert(cache.replace(cache.data(),cache.size())==AST_OK); // source lives through the copy
        assert(cache.size()==sizeof(replacement) && std::memcmp(cache.data(),replacement,sizeof(replacement))==0);
        assert(cache.replace(nullptr,0)==AST_OK && p.held==0);
        p.maximum=512;
    }
    {
        AstReceiptV1 receipt{};
        ast::VisibleDispatch dispatch(&receipt);
        assert(dispatch.enter(512));
        auto* allocation=static_cast<uint8_t*>(ast::allocate_host_block(32,64));
        assert(allocation && reinterpret_cast<uintptr_t>(allocation)%64==0);
        std::memset(allocation,0x71,32);
        const auto first=p.held;
        assert(first>=32+sizeof(ast::HostBlock));
        assert(!ast::reallocate_host_block(allocation,512,64));
        assert(p.held==first && allocation[31]==0x71);
        auto* expanded=static_cast<uint8_t*>(ast::reallocate_host_block(allocation,80,64));
        assert(expanded && expanded[31]==0x71);
        assert(p.held>first);
        // A separate live host session occupies the same process grant.
        const auto next=p.held;
        assert(claim(&p,p.maximum-next));
        assert(!ast::allocate_host_block(1,1));
        release(&p,p.maximum-next);
        assert(!ast::reallocate_host_block(expanded,0,64));
        assert(p.held==0);
        auto held=std::allocate_shared<int>(ast::HostAllocator<int>{},37);
        auto copy=held;held.reset();
        assert(*copy==37 && p.held>0);
        const auto callback=p.held;
        auto owner=ast::make_host_unique<int>(41);
        assert(*owner==41 && p.held>callback);
        owner.reset();assert(p.held==callback);
        copy.reset();assert(p.held==0);
    }
}
