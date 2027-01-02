package com.shadow.allthings.script

/**
 * 脚本 API 宿主桥：JNI 唯一的回调面。
 *
 * 脚本里每个 `click/swipe/text/launch/http/file…` 最终都变成 `__shadowNative(name, argsJson)`，
 * 经 native 侧同步回调到 [nativeDispatch]。绑定是按线程的（[withHost]），
 * 因此多个脚本各跑各的宿主会话，互不串线；未绑定宿主时如实报错，绝不假成功。
 */
object ScriptApiHost {

    private val binder = ThreadLocal<((String, String) -> String)?>()

    /** 由 JNI（quickjs_jni.c）同步调用：返回 {"ok":true,"result":…} 或 {"ok":false,"error":"…"}。 */
    @JvmStatic
    fun nativeDispatch(name: String, argsJson: String): String {
        val host = binder.get() ?: return "{\"ok\":false,\"error\":\"脚本 API 未绑定宿主\"}"
        return try {
            host(name, argsJson)
        } catch (t: Throwable) {
            "{\"ok\":false,\"error\":\"脚本 API 宿主异常：${sanitize(t.message ?: t.javaClass.simpleName)}\"}"
        }
    }

    /** 在当前线程绑定宿主回调，执行完自动恢复。 */
    fun <T> withHost(host: (String, String) -> String, block: () -> T): T {
        val previous = binder.get()
        binder.set(host)
        return try {
            block()
        } finally {
            if (previous == null) binder.remove() else binder.set(previous)
        }
    }

    private fun sanitize(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "'").replace("\n", " ").take(160)
}
