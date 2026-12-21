/*
 * Apply belle-sip additional hosts file (catalog domain → primary_external_ip).
 * Symbols live in already-loaded liblinphone.so — resolve via dlsym.
 */
#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <string.h>

#define LOG_TAG "CatalogDnsHosts"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef void *(*linphone_core_get_sal_fn)(const void *lc);
typedef void (*sal_set_dns_user_hosts_file_fn)(void *sal, const char *hosts_file);

static int apply_hosts(long core_ptr, const char *path) {
    void *lib = dlopen("liblinphone.so", RTLD_NOW);
    if (!lib) {
        lib = dlopen(NULL, RTLD_NOW);
    }
    if (!lib) {
        LOGE("dlopen liblinphone failed: %s", dlerror());
        return 0;
    }

    linphone_core_get_sal_fn get_sal =
        (linphone_core_get_sal_fn)dlsym(lib, "linphone_core_get_sal");
    sal_set_dns_user_hosts_file_fn set_hosts =
        (sal_set_dns_user_hosts_file_fn)dlsym(lib, "sal_set_dns_user_hosts_file");
    if (!get_sal || !set_hosts) {
        LOGE("dlsym failed get_sal=%p set_hosts=%p err=%s", get_sal, set_hosts, dlerror());
        return 0;
    }

    void *sal = get_sal((const void *)core_ptr);
    if (!sal) {
        LOGE("linphone_core_get_sal returned null");
        return 0;
    }
    set_hosts(sal, path);
    LOGI("sal_set_dns_user_hosts_file(%s)", path);
    return 1;
}

JNIEXPORT jboolean JNICALL
Java_org_linphone_core_dns_CatalogDnsHostsNative_nativeSetUserHostsFile(
    JNIEnv *env,
    jclass clazz,
    jlong corePtr,
    jstring pathJava
) {
    if (corePtr == 0 || pathJava == NULL) {
        return JNI_FALSE;
    }
    const char *path = (*env)->GetStringUTFChars(env, pathJava, NULL);
    if (!path) {
        return JNI_FALSE;
    }
    int ok = apply_hosts((long)corePtr, path);
    (*env)->ReleaseStringUTFChars(env, pathJava, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}
