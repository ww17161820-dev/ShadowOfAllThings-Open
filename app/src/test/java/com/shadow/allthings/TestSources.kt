package com.shadow.allthings

import java.io.File

/**
 * 批次 F4：源码按模块下沉（:core:data / :core:common / :core:model）后，
 * 测试里对「app 相对路径」的源码定位必须能回退到 core 模块的源码目录。
 *
 * 传 `src/main/java/com/shadow/allthings/data/ShadowDb.kt` 或
 * `app/src/main/java/com/shadow/allthings/data/ShadowDb.kt` 都能定位到
 * 实际所在模块（app / core:data / core:common / core:model / core:designsystem）。
 */
object TestSources {

    private val moduleRoots = listOf(
        "app/src/main/java",
        "core/data/src/main/kotlin",
        "core/common/src/main/kotlin",
        "core/model/src/main/kotlin",
        "core/designsystem/src/main/java",
    )

    private val pkgPrefixes = listOf(
        "src/main/java/com/shadow/allthings/",
        "app/src/main/java/com/shadow/allthings/",
        "src/main/kotlin/com/shadow/allthings/",
    )

    fun repoRoot(): File {
        var d = File("").absoluteFile
        while (!File(d, "settings.gradle.kts").isFile && d.parentFile != null) d = d.parentFile!!
        return d
    }

    fun resolve(relative: String): File {
        val root = repoRoot()
        val direct = listOf(File(relative), File(root, relative))
        direct.firstOrNull { it.isFile }?.let { return it }
        val pkgRel = pkgPrefixes.firstOrNull { relative.startsWith(it) }
            ?.let { relative.removePrefix(it) }
        if (pkgRel != null) {
            for (base in moduleRoots) {
                val f = File(root, "$base/com/shadow/allthings/$pkgRel")
                if (f.isFile) return f
            }
        }
        return File(root, relative)
    }
}
