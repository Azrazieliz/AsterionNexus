#include <jni.h>
#include <unistd.h>
#include <errno.h>
#include <stdlib.h>
#include <string.h>
/* yt-dlp's Android Python wrapper may ignore its absolute output override.
 * Anchor its relative temporary files in the selected private staging dir.
 */
JNIEXPORT jint JNICALL Java_com_asterion_videoflow_AsterionCwd_cd(
    JNIEnv *env, jobject self, jbyteArray path) {
    (void)self;
    if (path == NULL) return EINVAL;
    const jsize count = (*env)->GetArrayLength(env,path);
    if (count <= 0) return EINVAL;
    char *p = malloc((size_t)count + 1);
    if (p == NULL) return ENOMEM;
    (*env)->GetByteArrayRegion(env,path,0,count,(jbyte *)p);
    if ((*env)->ExceptionCheck(env) || memchr(p,'\0',(size_t)count)) {
        free(p);
        return EINVAL;
    }
    p[count] = '\0';
    const int result = chdir(p);
    const int code = result == 0 ? 0 : errno;
    free(p);
    return code;
}
