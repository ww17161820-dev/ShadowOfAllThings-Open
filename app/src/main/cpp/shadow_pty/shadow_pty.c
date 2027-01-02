/*
 * libshadowpty —— 真 PTY 会话（forkpty + poll），给内置终端用。
 *
 * 设计：
 *  - 一个会话 = 一个 master fd + 一个子进程（/system/bin/sh）；
 *  - fd 本身作为句柄返回给 Kotlin，关闭后槽位立刻释放；
 *  - 读用 poll(timeout) 避免阻塞线程退出，写处理 EAGAIN/EINTR；
 *  - resize 走 ioctl(TIOCSWINSZ)，内核自动给前台进程组发 SIGWINCH。
 */
#define _GNU_SOURCE
#include <jni.h>
#include <pty.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <poll.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <android/log.h>

#define TAG "ShadowPty"
#define MAX_SLOTS 16

static int g_fd[MAX_SLOTS];
static pid_t g_pid[MAX_SLOTS];
static int g_inited = 0;

static void ensure_init(void) {
    if (g_inited) return;
    for (int i = 0; i < MAX_SLOTS; i++) { g_fd[i] = -1; g_pid[i] = -1; }
    g_inited = 1;
}

static int slot_of_fd(int fd) {
    ensure_init();
    if (fd < 0) return -1;
    for (int i = 0; i < MAX_SLOTS; i++) if (g_fd[i] == fd) return i;
    return -1;
}

static int slot_alloc(void) {
    ensure_init();
    for (int i = 0; i < MAX_SLOTS; i++) if (g_fd[i] < 0) return i;
    return -1;
}

static char **to_c_array(JNIEnv *env, jobjectArray arr, int *out_len) {
    *out_len = 0;
    if (arr == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, arr);
    if (n <= 0) return NULL;
    char **res = (char **)calloc((size_t)n + 1, sizeof(char *));
    if (!res) return NULL;
    for (jsize i = 0; i < n; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
        if (s == NULL) { res[i] = strdup(""); continue; }
        const char *u = (*env)->GetStringUTFChars(env, s, NULL);
        res[i] = u ? strdup(u) : strdup("");
        if (u) (*env)->ReleaseStringUTFChars(env, s, u);
        (*env)->DeleteLocalRef(env, s);
    }
    *out_len = (int)n;
    return res;
}

static void free_c_array(char **a, int n) {
    if (!a) return;
    for (int i = 0; i < n; i++) free(a[i]);
    free(a);
}

JNIEXPORT jint JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeSpawn(JNIEnv *env, jobject thiz,
                                                         jobjectArray argv, jobjectArray envp,
                                                         jint rows, jint cols) {
    (void)thiz;
    int argc = 0, envc = 0;
    char **args = to_c_array(env, argv, &argc);
    char **envs = to_c_array(env, envp, &envc);
    if (!args || argc < 1) {
        free_c_array(args, argc);
        free_c_array(envs, envc);
        return -1;
    }
    int slot = slot_alloc();
    if (slot < 0) {
        free_c_array(args, argc);
        free_c_array(envs, envc);
        return -2;
    }

    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);

    int master = -1;
    pid_t pid = forkpty(&master, NULL, NULL, &ws);
    if (pid < 0) {
        free_c_array(args, argc);
        free_c_array(envs, envc);
        return -3;
    }
    if (pid == 0) {
        /* 子进程：复位信号掩码，执行 shell */
        signal(SIGPIPE, SIG_DFL);
        signal(SIGCHLD, SIG_DFL);
        if (envc > 0) execve(args[0], args, envs);
        else execv(args[0], args);
        _exit(127);
    }

    int flags = fcntl(master, F_GETFL, 0);
    if (flags >= 0) fcntl(master, F_SETFL, flags | O_NONBLOCK);

    g_fd[slot] = master;
    g_pid[slot] = pid;
    free_c_array(args, argc);
    free_c_array(envs, envc);
    return master;
}

JNIEXPORT jint JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeRead(JNIEnv *env, jobject thiz,
                                                        jint fd, jbyteArray buf, jint timeoutMs) {
    (void)thiz;
    if (slot_of_fd(fd) < 0) return -1;
    struct pollfd p;
    p.fd = fd;
    p.events = POLLIN;
    p.revents = 0;
    int pr = poll(&p, 1, timeoutMs < 0 ? 0 : timeoutMs);
    if (pr == 0) return 0;
    if (pr < 0) return (errno == EINTR) ? 0 : -2;
    if (p.revents & (POLLIN | POLLHUP | POLLERR)) {
        jsize cap = (*env)->GetArrayLength(env, buf);
        if (cap > 8192) cap = 8192;
        if (cap <= 0) return 0;
        char tmp[8192];
        ssize_t n = read(fd, tmp, (size_t)cap);
        if (n > 0) {
            (*env)->SetByteArrayRegion(env, buf, 0, (jsize)n, (jbyte *)tmp);
            return (jint)n;
        }
        if (n == 0) return -2;
        if (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) return 0;
        return -2;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeWrite(JNIEnv *env, jobject thiz,
                                                         jint fd, jbyteArray data) {
    (void)thiz;
    if (slot_of_fd(fd) < 0) return -1;
    jsize len = (*env)->GetArrayLength(env, data);
    if (len <= 0) return 0;
    jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) return -1;
    ssize_t off = 0;
    int guard = 0;
    while (off < len && guard < 200) {
        ssize_t w = write(fd, bytes + off, (size_t)(len - off));
        if (w > 0) { off += w; continue; }
        if (w < 0 && errno == EINTR) { guard++; continue; }
        if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            struct pollfd p;
            p.fd = fd; p.events = POLLOUT; p.revents = 0;
            poll(&p, 1, 100);
            guard++;
            continue;
        }
        break;
    }
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return (jint)off;
}

JNIEXPORT jboolean JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeResize(JNIEnv *env, jobject thiz,
                                                          jint fd, jint rows, jint cols) {
    (void)env;
    (void)thiz;
    if (slot_of_fd(fd) < 0) return JNI_FALSE;
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    return ioctl(fd, TIOCSWINSZ, &ws) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativePid(JNIEnv *env, jobject thiz, jint fd) {
    (void)env;
    (void)thiz;
    int s = slot_of_fd(fd);
    return s < 0 ? -1 : (jint)g_pid[s];
}

JNIEXPORT void JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeClose(JNIEnv *env, jobject thiz, jint fd) {
    (void)env;
    (void)thiz;
    int s = slot_of_fd(fd);
    if (s < 0) return;
    pid_t pid = g_pid[s];
    g_fd[s] = -1;
    g_pid[s] = -1;
    if (pid > 0) kill(pid, SIGHUP);
    close(fd);
    if (pid > 0) {
        for (int i = 0; i < 10; i++) {
            int st = 0;
            pid_t r = waitpid(pid, &st, WNOHANG);
            if (r != 0) { pid = -1; break; }
            usleep(5000);
        }
        if (pid > 0) {
            kill(pid, SIGKILL);
            waitpid(pid, NULL, WNOHANG);
        }
    }
}

JNIEXPORT jint JNICALL
Java_com_shadow_allthings_terminal_ShadowPty_nativeSlots(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    ensure_init();
    int n = 0;
    for (int i = 0; i < MAX_SLOTS; i++) if (g_fd[i] >= 0) n++;
    return n;
}
