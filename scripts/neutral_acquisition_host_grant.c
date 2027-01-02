/* Source-only laboratory process admission. Uses the existing public host
 * ABI in the same process as the Java acquisition wrapper, before native
 * activity. The caller supplies a conservative measured host budget and the
 * exact fresh ELF path; no Android bridge or owner grant is fabricated. */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>

__attribute__((constructor)) static void admit_native_host(void) {
    const char *path = getenv("NEXUS_TEST_NATIVE_ELF");
    const char *wire = getenv("NEXUS_TEST_NATIVE_MEMORY");
    char *end = NULL;
    errno = 0;
    unsigned long long bytes = wire ? strtoull(wire, &end, 10) : 0;
    if (!path || path[0] != '/' || !wire || errno || !end || *end || bytes < (16ULL << 20)) {
        fputs("Invalid test-only native process admission\n", stderr); _exit(70);
    }
    void *lib = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!lib) {fprintf(stderr,"Native host grant could not open exact ELF: %s\n",dlerror());_exit(70);}
    int (*configure)(uint64_t) = (int (*)(uint64_t))dlsym(lib, "ast_configure_process_memory");
    if (!configure || configure((uint64_t)bytes) != 0) {
        fputs("Actual native host process rejected memory admission\n", stderr); _exit(70);
    }
    fprintf(stderr,"Actual host native process memory grant: %llu bytes\n",bytes);
    /* Keep this exact handle alive until process exit: Java must reopen the
     * very same configured library, not unload/reload an unmetered instance. */
}
