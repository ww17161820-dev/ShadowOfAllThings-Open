/*
 * JNI 薄壳：只做 jstring ↔ C 字符串的搬运，所有求值逻辑在 shadow_qjs_core.c 里，
 * 那份代码可以直接在桌面上编出来跑（见仓库外的手工验证），不用真机就能验算法。
 */
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "shadow_qjs_core.h"

static jstring new_jstring(JNIEnv *env, const char *s) {
    return (*env)->NewStringUTF(env, s ? s : "");
}

/* 宿主桥缓存：JNI 回调只在 nativeEvalHost 的 Kotlin 线程里同步发生，首次进入时建全局引用。 */
static JavaVM *g_host_vm = NULL;
static jclass g_host_class = NULL;
static jmethodID g_host_dispatch = NULL;

static char *jni_host_call(const char *name, const char *args_json, void *ud) {
    (void) ud;
    if (!g_host_vm || !g_host_class || !g_host_dispatch) return NULL;
    JNIEnv *env = NULL;
    if ((*g_host_vm)->GetEnv(g_host_vm, (void **) &env, JNI_VERSION_1_6) != JNI_OK || !env) {
        return NULL;
    }
    jstring jname = (*env)->NewStringUTF(env, name ? name : "");
    jstring jargs = (*env)->NewStringUTF(env, args_json ? args_json : "[]");
    if (!jname || !jargs) {
        if (jname) (*env)->DeleteLocalRef(env, jname);
        if (jargs) (*env)->DeleteLocalRef(env, jargs);
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return NULL;
    }
    jstring jreply = (jstring) (*env)->CallStaticObjectMethod(
            env, g_host_class, g_host_dispatch, jname, jargs);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        jreply = NULL;
    }
    char *out = NULL;
    if (jreply) {
        const char *chars = (*env)->GetStringUTFChars(env, jreply, NULL);
        if (chars) {
            out = strdup(chars);
            (*env)->ReleaseStringUTFChars(env, jreply, chars);
        }
        (*env)->DeleteLocalRef(env, jreply);
    }
    (*env)->DeleteLocalRef(env, jname);
    (*env)->DeleteLocalRef(env, jargs);
    return out;
}

static int ensure_host_bridge(JNIEnv *env) {
    if (g_host_class && g_host_dispatch) return 1;
    if (!g_host_vm) (*env)->GetJavaVM(env, &g_host_vm);
    if (!g_host_vm) return 0;
    jclass local = (*env)->FindClass(env, "com/shadow/allthings/script/ScriptApiHost");
    if (!local) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    g_host_class = (jclass) (*env)->NewGlobalRef(env, local);
    (*env)->DeleteLocalRef(env, local);
    if (!g_host_class) return 0;
    g_host_dispatch = (*env)->GetStaticMethodID(
            env, g_host_class, "nativeDispatch",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    if (!g_host_dispatch) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    return 1;
}

static jobjectArray build_result(JNIEnv *env, ShadowEval *eval) {
    jclass string_class = (*env)->FindClass(env, "java/lang/String");
    jobjectArray result = (*env)->NewObjectArray(env, 4, string_class, NULL);

    char elapsed_buf[24];
    snprintf(elapsed_buf, sizeof(elapsed_buf), "%lld", eval->elapsed_ms);

    (*env)->SetObjectArrayElement(env, result, 0, new_jstring(env, eval->ok ? "1" : "0"));
    (*env)->SetObjectArrayElement(env, result, 1, new_jstring(env, eval->output ? eval->output : ""));
    (*env)->SetObjectArrayElement(env, result, 2, new_jstring(env, eval->error ? eval->error : ""));
    (*env)->SetObjectArrayElement(env, result, 3, new_jstring(env, elapsed_buf));
    return result;
}

JNIEXPORT jstring JNICALL
Java_com_shadow_allthings_script_QuickJsBridge_nativeVersion(JNIEnv *env, jobject thiz) {
    (void) thiz;
    return new_jstring(env, shadow_qjs_version());
}

/* 返回 [ok, output, error, elapsedMs] */
JNIEXPORT jobjectArray JNICALL
Java_com_shadow_allthings_script_QuickJsBridge_nativeEval(
        JNIEnv *env, jobject thiz, jstring jcode, jint timeout_ms, jint memory_kb) {
    (void) thiz;
    if (!jcode) return NULL;
    const char *code = (*env)->GetStringUTFChars(env, jcode, NULL);
    if (!code) return NULL;

    ShadowEval eval;
    shadow_qjs_eval(code, timeout_ms, memory_kb, &eval);

    jobjectArray result = build_result(env, &eval);
    shadow_qjs_free(&eval);
    (*env)->ReleaseStringUTFChars(env, jcode, code);
    return result;
}

/*
 * 带宿主回调的求值：脚本里 __shadowNative(name, argsJson) → ScriptApiHost.nativeDispatch。
 * 宿主桥建不起来时仍正常求值（只是没有宿主能力），不崩不静默吞异常。
 */
JNIEXPORT jobjectArray JNICALL
Java_com_shadow_allthings_script_QuickJsBridge_nativeEvalHost(
        JNIEnv *env, jobject thiz, jstring jcode, jint timeout_ms, jint memory_kb) {
    (void) thiz;
    if (!jcode) return NULL;
    const char *code = (*env)->GetStringUTFChars(env, jcode, NULL);
    if (!code) return NULL;

    int host_ok = ensure_host_bridge(env);
    ShadowEval eval;
    shadow_qjs_eval_host(code, timeout_ms, memory_kb, host_ok ? jni_host_call : NULL, NULL, &eval);

    jobjectArray result = build_result(env, &eval);
    shadow_qjs_free(&eval);
    (*env)->ReleaseStringUTFChars(env, jcode, code);
    return result;
}
