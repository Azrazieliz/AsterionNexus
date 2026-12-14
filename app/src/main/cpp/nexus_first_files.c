#include <dlfcn.h>
#include <jni.h>
#include <stdlib.h>
#include "asterion.h"

/* Only the private standalone candidate constructor, never an arbitrary symbol/call boundary.
 * The same Files shared object as NativePackage supplies admission and owns
 * the returned buffer. It has already been loaded by the host class loader. */
typedef uint32_t (*version_fn)(void);
typedef AstBuffer (*construct_fn)(const uint8_t *, size_t);
typedef void (*release_fn)(void *, size_t);

static jbyteArray failed(JNIEnv *env, const char *message) {
    if (!(*env)->ExceptionCheck(env)) {
        jclass error = (*env)->FindClass(env, "java/io/IOException");
        if (error) (*env)->ThrowNew(env, error, message);
    }
    return NULL;
}

typedef uint64_t (*begin_fn)(void);
typedef void (*close_fn)(uint64_t);
typedef AstBuffer (*stage_fn)(uint64_t, const uint8_t *, size_t, uint64_t);

JNIEXPORT jlong JNICALL
Java_com_asterion_nexus_NexusFirstFiles_begin0(JNIEnv *env, jobject receiver) {
    (void)env;
    (void)receiver;
    void *store = dlopen("libasterion_store.so", RTLD_NOW | RTLD_LOCAL | RTLD_NOLOAD);
    if (!store) return 0;
    begin_fn begin = (begin_fn)dlsym(store, "ast_stage_begin");
    uint64_t ticket = begin && dlsym(store, "ast_stage_close") && dlsym(store, "ast_stage_interruptible") ? begin() : 0;
    dlclose(store);
    return (jlong)ticket;
}

JNIEXPORT void JNICALL
Java_com_asterion_nexus_NexusFirstFiles_close0(JNIEnv *env, jobject receiver, jlong ticket) {
    (void)env;
    (void)receiver;
    void *store = dlopen("libasterion_store.so", RTLD_NOW | RTLD_LOCAL | RTLD_NOLOAD);
    if (!store) return;
    close_fn end = (close_fn)dlsym(store, "ast_stage_close");
    if (end) end((uint64_t)ticket);
    dlclose(store);
}

/* Repeat the managed check at the actual JNI transfer, before malloc. A
 * plan cannot set its own admission. The Files visitor independently meters
 * shape, allocation and work while the exact control bytes remain live. */
static int stage_extent(JNIEnv *env, jsize count) {
    if (count <= 0 || count > (64 << 20)) return 0;
    jclass type = (*env)->FindClass(env, "java/lang/Runtime");
    if (!type) return 0;
    jmethodID runtime = (*env)->GetStaticMethodID(env, type, "getRuntime", "()Ljava/lang/Runtime;");
    if (!runtime) return 0;
    jmethodID maximum = (*env)->GetMethodID(env, type, "maxMemory", "()J");
    if (!maximum) return 0;
    jmethodID total = (*env)->GetMethodID(env, type, "totalMemory", "()J");
    if (!total) return 0;
    jmethodID free_bytes = (*env)->GetMethodID(env, type, "freeMemory", "()J");
    if (!free_bytes) return 0;
    jobject vm = (*env)->CallStaticObjectMethod(env, type, runtime);
    if ((*env)->ExceptionCheck(env) || !vm) return 0;
    jlong heap = (*env)->CallLongMethod(env, vm, maximum);
    if ((*env)->ExceptionCheck(env) || heap <= 0) return 0;
    jlong committed = (*env)->CallLongMethod(env, vm, total);
    if ((*env)->ExceptionCheck(env) || committed < 0 || committed > heap) return 0;
    jlong available = (*env)->CallLongMethod(env, vm, free_bytes);
    if ((*env)->ExceptionCheck(env) || available < 0 || available > committed) return 0;
    jlong plan = heap / 32;
    if (plan < (6 << 20)) plan = 6 << 20;
    return count <= plan + (2 << 20) && count <= (heap - committed + available) / 4;
}

static jbyteArray stage_file(JNIEnv *env, jbyteArray request, uint64_t ticket, int reviewing) {
    const jsize count = request ? (*env)->GetArrayLength(env, request) : 0;
    if (reviewing ? (count <= 0 || count > (8 << 20)) : !stage_extent(env, count))
        return failed(env, "First-file construction envelope exceeds its limit");
    void *store = dlopen("libasterion_store.so", RTLD_NOW | RTLD_LOCAL | RTLD_NOLOAD);
    if (!store) return failed(env, "The integrated Files runtime is unavailable");
    version_fn version = (version_fn)dlsym(store, "ast_abi_version");
    construct_fn construct = (construct_fn)dlsym(store, "ast_stage_candidate");
    stage_fn stage = (stage_fn)dlsym(store, reviewing ? "ast_phone_review" : "ast_stage_interruptible");
    release_fn release = (release_fn)dlsym(store, "ast_free");
    if (!version || version() != 1 || !construct || (ticket && !stage) || !release) {
        dlclose(store);
        return failed(env, "Standalone Files construction is unavailable in this runtime");
    }
    uint8_t *argument = malloc((size_t)count);
    if (!argument) {
        dlclose(store);
        return failed(env, "First-file control buffer unavailable");
    }
    (*env)->GetByteArrayRegion(env, request, 0, count, (jbyte *)argument);
    if ((*env)->ExceptionCheck(env)) {
        free(argument);
        dlclose(store);
        return NULL;
    }
    AstBuffer result = ticket ? stage(ticket, argument, (size_t)count, 2u << 20)
                              : construct(argument, (size_t)count);
    free(argument);
    jbyteArray response = NULL;
    if (result.status == 0 && result.data && result.len && result.len <= (2u << 20)) {
        response = (*env)->NewByteArray(env, (jsize)result.len);
        if (response) (*env)->SetByteArrayRegion(env, response, 0, (jsize)result.len, (const jbyte *)result.data);
    }
    if (result.data) release(result.data, result.len);
    dlclose(store);
    if (!response && reviewing) return failed(env, "Independent observation stopped. Check original evidence, prior exposure, trust and resource limits.");
    if (!response) return failed(env, result.status == 0
        ? "Files returned no complete bounded construction receipt. Reopen the retained first file."
        : "Files rejected construction. Check the signer, exact chunks, operative profile and resource grant.");
    return response;
}

JNIEXPORT jbyteArray JNICALL
Java_com_asterion_nexus_NexusFirstFiles_construct0(JNIEnv *env, jobject receiver, jbyteArray request) {
    (void)receiver;
    return stage_file(env, request, 0, 0);
}

JNIEXPORT jbyteArray JNICALL
Java_com_asterion_nexus_NexusFirstFiles_stage0(JNIEnv *env, jobject receiver, jbyteArray request, jlong ticket) {
    (void)receiver;
    if (ticket <= 0) return failed(env, "Invalid construction ticket");
    return stage_file(env, request, (uint64_t)ticket, 0);
}

JNIEXPORT jbyteArray JNICALL
Java_com_asterion_nexus_NexusFirstFiles_review0(JNIEnv *env, jobject receiver, jbyteArray request, jlong ticket) {
    (void)receiver;
    if (ticket <= 0) return failed(env, "Invalid evaluator ticket");
    return stage_file(env, request, (uint64_t)ticket, 1);
}
