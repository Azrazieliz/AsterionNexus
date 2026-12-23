#ifndef ASTERION_H
#define ASTERION_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
typedef struct { uint8_t *data; size_t len; int32_t status; } AstBuffer;
uint32_t ast_abi_version(void);
/* Trusted override set once before native operation. Android has a
 * default process grant; portable hosts may configure one explicitly.
 * The grant covers admitted registered/typed runtime work, owned backend
 * memory and returned ABI buffers. Explicit mode is neutral-only.
 * Out-of-scope host and opaque vendor/OS bytes are not reported as measured. */
int32_t ast_configure_process_memory(uint64_t maximum_bytes);
/* Host observation: [maximum, live, peak] admitted bytes, not RSS. Returns
 * 2 before configuration, 1 for invalid arguments and 0 on success. */
int32_t ast_process_memory_usage(uint64_t* out, size_t count);
AstBuffer ast_open(const uint8_t *options_json, size_t length);
AstBuffer ast_request(uint64_t handle, const uint8_t *request_json, size_t length);
/* Host-only construction. No file-originated kernel can call this boundary. */
AstBuffer ast_construct(const uint8_t *construction_json, size_t length);
AstBuffer ast_stage_candidate(const uint8_t *candidate_json, size_t length);
/* Optional one-shot stage. A zero ticket means unavailable. Always close
 * after use. Closing concurrently also requests cancellation. A stage
 * already linked at that boundary remains private to its caller. */
uint64_t ast_stage_begin(void);
void ast_stage_close(uint64_t ticket);
AstBuffer ast_stage_interruptible(uint64_t ticket, const uint8_t *candidate_json, size_t length, uint64_t reply_limit);
/* Dedicated on-device review only. One ast_stage_begin ticket per
 * slice. Close on cancellation and after return. No general signing API. */
AstBuffer ast_phone_review(uint64_t ticket, const uint8_t *request, size_t length, uint64_t reply_limit);
AstBuffer ast_publish_candidate(const uint8_t *candidate_json, size_t length);
AstBuffer ast_transaction(const uint8_t *transaction_json, size_t length);
AstBuffer ast_evolution(const uint8_t *evaluation_json, size_t length);
/* Durable task control. Stage execution requires ast_request on a live session. */
AstBuffer ast_task(const uint8_t *task_json, size_t length);
AstBuffer ast_frame(uint64_t handle, uint32_t width, uint32_t height);
AstBuffer ast_object_frame(uint64_t handle, const uint8_t *view_json, size_t length, uint32_t width, uint32_t height);
AstBuffer ast_range(uint64_t handle, const uint8_t *resource_name, size_t length, uint64_t start, uint64_t end);
void ast_cancel(uint64_t handle);
void ast_close(uint64_t handle);
void ast_free(void *data, size_t len);
#ifdef __cplusplus
}
#endif
#endif
