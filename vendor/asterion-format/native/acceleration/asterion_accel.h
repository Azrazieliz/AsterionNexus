#ifndef ASTERION_ACCEL_V1_H
#define ASTERION_ACCEL_V1_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
/* Generic numerical ABI. The driver owns no model, weights or domain policy.
 * Backends are explicit; a successful GPU/HTP receipt never names a CPU path.
 * All outputs are private scratch until Rust checks cancellation and fidelity. */
enum { AST_ACCEL_ABI=1, AST_BACKEND_VULKAN=1, AST_BACKEND_QNN_HTP=2, AST_BACKEND_CPU_NEON=3 };
enum { AST_F32=1, AST_F16=2, AST_I8=3 };
enum { AST_FORWARD=0, AST_BACKWARD=1, AST_UPDATE=2 };
enum { AST_OK=0, AST_UNAVAILABLE=1, AST_UNSUPPORTED=2, AST_LIMIT=3,
       AST_CANCELLED=4, AST_DEVICE_LOST=5, AST_INVALID=6, AST_THERMAL=7 };
enum { AST_ADD=1, AST_SUB=2, AST_MUL=3, AST_DIV=4, AST_RELU=5,
       AST_SIGMOID=6, AST_SILU=7, AST_TANH=8, AST_EXP=9, AST_LOG=10,
       AST_SQRT=11, AST_SIN=12, AST_COS=13, AST_SOFTPLUS=14, AST_CLAMP=15,
       AST_LINEAR=20, AST_MATMUL=21, AST_CONV=22, AST_CONV_TRANSPOSE=23,
       AST_RMS_NORM=24, AST_GROUP_NORM=25, AST_SOFTMAX=26, AST_ATTENTION=27,
       AST_BILINEAR=28, AST_ADAMW=40 };
typedef int (*AstCancelFn)(void*);
typedef struct {
    const float* data;
    uint64_t count;
    uint32_t rank;
    uint32_t dims[16];
    /* Fixed calibrated quantization. No per-call min/max re-interpretation. */
    float scale;
    int32_t zero_point;
} AstTensorV1;
typedef struct {
    uint32_t abi, backend, precision, stage, operation, argument, input_count;
    uint32_t params[32];
    float scalars[16];
    AstTensorV1 inputs[6];
    AstTensorV1 output;
    float* destination;
    uint64_t maximum_bytes, maximum_work, timeout_ns;
    AstCancelFn cancelled;
    void* cancellation;
} AstDispatchV1;
typedef struct {
    uint32_t abi, backend, precision, status;
    uint64_t prepare_ns, upload_ns, execute_ns, download_ns, submitted_work;
    uint64_t allocated_bytes, transfer_bytes, cache_hits;
    uint64_t process_rss_before, process_rss_after, system_available_bytes;
    uint32_t device_vendor, device_id, driver_version, thermal_status;
    char diagnostic[192];
    char driver_digest[65];
    char backend_build[256];
    char hardware_identity[512];
} AstReceiptV1;
/* Trusted host only. The owner and atomic, non-reentrant callbacks must
 * remain live for the process, including any draining vendor callback. */
typedef int (*AstAcquireBytesFn)(void*, uint64_t);
typedef void (*AstReleaseBytesFn)(void*, uint64_t);
int asterion_accel_bind_process_memory_v1(void*, AstAcquireBytesFn, AstReleaseBytesFn);
/* OS observation only. Returns no estimate of private vendor allocations. */
int asterion_accel_system_memory_v1(uint64_t* available, uint64_t* total);
int asterion_accel_dispatch_v1(const AstDispatchV1*, AstReceiptV1*);
/* Optional separate timing extension; the existing receipt and request ABI
 * remain unchanged. Times describe observed submissions and completions,
 * not GPU occupancy or dependency-connected training throughput. */
typedef struct {
    uint64_t first_submit_ns,last_completion_ns,submissions,completions;
} AstTimingV1;
int asterion_accel_dispatch_timed_v1(const AstDispatchV1*, AstReceiptV1*, AstTimingV1*);
/* Observation only: Rust owns the NEON instructions. This cannot assert that
 * any numerical work ran; it supplies the actual Android host/code identity. */
int asterion_accel_host_receipt_v1(AstReceiptV1*);
uint32_t asterion_accel_thermal_status_v1(void);
uint64_t asterion_accel_monotonic_ns_v1(void);
#ifdef ASTERION_PHONE_QUALIFICATION_FIXTURES
int asterion_accel_fixture_arm_v1(uint32_t mode);
uint32_t asterion_accel_fixture_observed_v1(void);
/* Private qualification only: drop process-owned compiled state iff idle. */
int asterion_accel_fixture_discard_caches_v1(void);
#endif
/* Opaque caches are bounded host-owned bytes. No file-owned ambient path is
 * accepted. Imported bytes are disposable and may be rejected by the driver. */
int asterion_accel_cache_read_v1(uint32_t backend, void* bytes, uint64_t capacity, uint64_t* written);
int asterion_accel_cache_write_v1(uint32_t backend, const void* bytes, uint64_t length);
void asterion_accel_trim_v1(void);
void asterion_accel_thermal_v1(uint32_t status);
int asterion_accel_library_path_v1(const char* app_native_library_directory);
#ifdef __cplusplus
}
#endif
#endif
