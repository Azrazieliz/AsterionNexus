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

JNIEXPORT jbyteArray JNICALL
Java_com_asterion_nexus_NexusFirstFiles_construct0(JNIEnv *env, jobject receiver, jbyteArray request) {
    (void)receiver;
    const jsize count = request ? (*env)->GetArrayLength(env, request) : 0;
    if (count <= 0 || count > (8 << 20))
        return failed(env, "First-file construction envelope exceeds its limit");
    void *store = dlopen("libasterion_store.so", RTLD_NOW | RTLD_LOCAL | RTLD_NOLOAD);
    if (!store) return failed(env, "The integrated Files runtime is unavailable");
    version_fn version = (version_fn)dlsym(store, "ast_abi_version");
    construct_fn construct = (construct_fn)dlsym(store, "ast_stage_candidate");
    release_fn release = (release_fn)dlsym(store, "ast_free");
    if (!version || version() != 1 || !construct || !release) {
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
    AstBuffer result = construct(argument, (size_t)count);
    free(argument);
    jbyteArray response = NULL;
    if (result.status == 0 && result.data && result.len && result.len <= (2u << 20)) {
        response = (*env)->NewByteArray(env, (jsize)result.len);
        if (response) (*env)->SetByteArrayRegion(env, response, 0, (jsize)result.len, (const jbyte *)result.data);
    }
    if (result.data) release(result.data, result.len);
    dlclose(store);
    if (!response) return failed(env, result.status == 0
        ? "Files returned no complete bounded construction receipt. Reopen the retained first file."
        : "Files rejected construction. Check the signer, exact chunks, operative profile and resource grant.");
    return response;
}
