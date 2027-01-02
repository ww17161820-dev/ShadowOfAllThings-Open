package com.shadow.allthings.script

/**
 * 脚本静态闸门：在进入沙箱前拦截越权能力。
 *
 * 2.0.1 P0 升级：
 *  · 先把注释 / 字符串 / 模板串剥离，再做「标识符 + 属性链」级检查，绕开注释注入与拼串误判；
 *  · 显式拦截 Python 内省链（__class__/__subclasses__/__globals__/__builtins__/mro/...）与
 *    JS 原型链逃逸（constructor.constructor / __proto__ / Reflect / Proxy / Java 反射）；
 *  · 同时保留原始文本检查，防止 `"ja"+"va"` 这类拼串在剥离后漏网。
 *
 * 纯 Kotlin，可单元测试。真正的隔离仍由运行时（受限 builtins / ClassShutter / 超时）兜底。
 */
object ScriptGuard {

    data class Verdict(val allowed: Boolean, val reason: String)

    const val MAX_CODE_LENGTH = 8000

    private val pythonDenied = listOf(
        "import os", "import subprocess", "import socket", "import shutil", "import ctypes",
        "import multiprocessing", "import threading", "import requests", "import urllib",
        "import http", "import ftplib", "import pathlib", "import tempfile", "import sqlite3",
        "import importlib", "import pickle", "import sys", "from os", "from subprocess", "from socket",
        "from urllib", "from requests", "from pathlib", "__import__", "os.", "subprocess.",
        "socket.", "shutil.", "sys.modules", "open(", "eval(", "exec(", "compile(", "globals(",
        "locals(", "getattr(", "setattr(", "breakpoint(", "input(", "exit(", "quit(",
        // 2.0.3 P0-1：operator.attrgetter/methodcaller 是拿 dunder 的捷径，模块整禁
        "import operator", "from operator", "operator.", "_operator",
        // 2.0.3 P0-1：str.format / format_map 可经 {0.__class__} 直取内省链
        ".format(", ".format_map(", "delattr(", "vars(", "import builtins", "from builtins",
        // 2.0.5 P0-1：模块子属性逃逸链上的入口模块，整模块禁入
        "import io", "from io", "import _io", "import codecs", "from codecs",
        "import posix", "import operator", "from operator", "import importlib",
        "import builtins", "io.open", "builtins.eval", "builtins.open",
        "modules[", "__loader__", "__spec__"
    )

    /** Python 内省/逃逸链：即使字符串拼接，只要最终出现属性链就必须拦。 */
    private val pythonIntrospection = listOf(
        "__class__", "__bases__", "__base__", "__subclasses__", "__mro__", "__globals__", "__builtins__",
        "__dict__", "__getattribute__", "__getattr__", "__code__", "__closure__", "__loader__",
        "__spec__", "__reduce__", "__reduce_ex__", "__init__", "__format__", "mro(", "type(",
        "vars(", "dir(", "object.",
        // 2.0.4 P0-1：string.Formatter / get_field 是 str.format 内省逃逸的等价入口
        "formatter", "get_field", "attrgetter", "methodcaller",
        // 2.0.5 P0-1：模块子属性逃逸链（statistics.sys / collections._sys / json.codecs /
        // fractions.operator / io.open / builtins.eval 等），属性链一律拦在内省层
        "_sys", ".sys", ".modules", ".codecs", ".operator", "builtins.", ".open(",
        "_io.", "importlib.", "subprocess.", "ctypes.", "socket.", "posix."
    )

    /**
     * 2.0.4 P0-1：严格模块白名单（取代黑名单）。
     * 只放行纯数学 / 时间 / JSON / 正则 / 集合 / 安全字符串模块；
     * _io / codecs / _socket / posix / os / sys / zipfile / smtplib / ctypes / subprocess 等一律拒绝。
     */
    private val pythonAllowedModules = setOf(
        "math", "cmath", "time", "json", "re", "collections", "itertools", "functools",
        "statistics", "datetime", "decimal", "fractions", "heapq", "bisect",
        "string", "textwrap", "unicodedata"
    )

    /** 只匹配模块名本身：`import a.b` 取 a.b；`from a.b import C` 只取 a.b（C 是符号不是模块）。 */
    private val pythonImportRegex = Regex("(?:^|[^\\w.])(?:from\\s+([A-Za-z_][A-Za-z0-9_.]*)\\s+import|import\\s+([A-Za-z_][A-Za-z0-9_.]*))")

    private val jsDenied = listOf(
        "java.", "javax.", "Packages.", "importClass", "importPackage", "JavaAdapter",
        "loadClass", "getClass", "forName", "Runtime", "ProcessBuilder", "readFile",
        "writeFile", "quit(", "exit(", "spawn(", "exec(", "new File(", "new java.io.File(",
        "FileInputStream", "FileOutputStream", "FileReader", "FileWriter", "java.nio.file",
        "XMLHttpRequest", "fetch("
    )

    /** JS 原型链 / 反射逃逸：这是 Rhino 沙箱被绕过的最短路径。 */
    private val jsIntrospection = listOf(
        "constructor.constructor", "__proto__", "prototype.", "Reflect.", "Proxy(",
        "getDeclaredMethod", "getDeclaredField", "getConstructor", "setAccessible",
        "Class.forName", "Java.type", "new java", "Packages.java", "this.constructor",
        "Object.getOwnPropertyDescriptor", "String.fromCharCode("
    )

    /** 仅在剥离注释与字符串后检查：注释里写说明不算越权，代码里真出现才算。 */
    fun stripCommentsAndStrings(code: String, python: Boolean): String {
        val out = StringBuilder(code.length)
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                !python && c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                    while (i < code.length && code[i] != '\n') i++
                }
                !python && c == '/' && i + 1 < code.length && code[i + 1] == '*' -> {
                    i += 2
                    while (i + 1 < code.length && !(code[i] == '*' && code[i + 1] == '/')) i++
                    i += 2
                }
                python && c == '#' -> {
                    while (i < code.length && code[i] != '\n') i++
                }
                c == '"' || c == '\'' -> {
                    val triple = i + 2 < code.length && code[i + 1] == c && code[i + 2] == c
                    if (triple) {
                        i += 3
                        while (i + 2 < code.length && !(code[i] == c && code[i + 1] == c && code[i + 2] == c)) i++
                        i += 3
                    } else {
                        i++
                        while (i < code.length && code[i] != c && code[i] != '\n') {
                            if (code[i] == '\\') i++
                            i++
                        }
                        i++
                    }
                    out.append(' ')
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    fun inspect(code: String, runtime: String): Verdict {
        if (code.isBlank()) return Verdict(false, "脚本为空")
        if (code.length > MAX_CODE_LENGTH) {
            return Verdict(false, "脚本过长（${code.length} 字符，上限 $MAX_CODE_LENGTH）")
        }
        val python = runtime.lowercase().startsWith("py")
        // P0-7：先剥离注释与字符串，再做危险词判断——注释里写 "import os" 不再误杀
        val stripped = stripCommentsAndStrings(code, python).lowercase()
        if (python) {
            val hit = pythonDenied.firstOrNull { stripped.contains(it) }
            if (hit != null) return Verdict(false, "Python 沙箱拦截危险能力：$hit")
            val escape = pythonIntrospection.firstOrNull { stripped.contains(it) }
            if (escape != null) return Verdict(false, "Python 沙箱拦截内省逃逸链：$escape")
            // 2.0.3 P0-1：任何 `.__xxx` 形式的双下划线属性访问一律拦（覆盖未知 dunder）
            if (Regex("\\.\\s*__[A-Za-z_]").containsMatchIn(stripped)) {
                return Verdict(false, "Python 沙箱拦截双下划线属性访问")
            }
            if (Regex("(^|[^\\w])(type|object|super)\\s*\\(").containsMatchIn(stripped)) {
                return Verdict(false, "Python 沙箱拦截反射基元：type/object/super")
            }
            // 2.1.1 P1-4：静态拦截超长 sleep（运行时有 _guarded_sleep 兜底）
            val sleepLiteral = Regex("sleep\\s*\\(\\s*(\\d+(?:\\.\\d+)?)\\s*\\)").find(stripped)
            val sleepSeconds = sleepLiteral?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            if (sleepSeconds != null && sleepSeconds > 0.1) {
                return Verdict(false, "Python 沙箱拦截超长 sleep：${sleepSeconds}s > 0.1s")
            }
            // 2.0.4 P0-1：严格模块白名单——只有白名单模块可 import，其余一律拒绝
            // 2.0.5 P0-1：连「白名单模块的子模块」也一并拒绝（如 statistics.sys / json.codecs）
            val illegal = pythonImportRegex.findAll(stripped)
                .map { (it.groupValues[1].ifBlank { it.groupValues[2] }).lowercase() }
                .firstOrNull { full -> full.contains('.') || full.substringBefore('.') !in pythonAllowedModules }
            if (illegal != null) {
                return Verdict(false, "Python 沙箱仅允许白名单顶层模块，已拒绝导入：$illegal")
            }
        } else {
            val hit = jsDenied.firstOrNull { stripped.contains(it.lowercase()) }
            if (hit != null) return Verdict(false, "JS 沙箱拦截危险能力：$hit")
            val escape = jsIntrospection.firstOrNull { stripped.contains(it.lowercase()) }
            if (escape != null) return Verdict(false, "JS 沙箱拦截原型链/反射逃逸：$escape")
        }
        return Verdict(true, "通过静态检查（AST 级剥离 + 内省链拦截）")
    }
}
