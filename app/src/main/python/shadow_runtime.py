"""万物之影 · 本地 Python 沙箱运行时。

设计原则：
1. 只暴露表达式/算法能力，不暴露文件、进程、网络、反射等越权入口；
2. 步数与时间双重上限，超限立刻抛出并终止；
3. 输出统一 JSON，绝不把异常栈直接抛回 Kotlin，避免宿主崩溃。

2.0.5 P0-1：白名单模块也要「净化命名空间」。
历史漏洞：statistics.sys.modules["os"] / collections._sys / json.codecs /
fractions.operator / io.open / builtins.eval 这类**模块子属性逃逸**可以从白名单模块
的命名空间里反射到未授权模块。本版在加载每个白名单模块时剥离并代理净化：
  · 任何 types.ModuleType 子模块对象一律不导出（命中即 PermissionError）；
  · 任何下划线开头的属性（含 _sys / __class__ / __globals__）一律拒绝；
  · 只导出该模块真正公开的、非模块对象的属性，且代理对象本身拦截一切下划线访问。
"""

import ast
import builtins
import io
import json
import math as _math_host
import re as _re_host
import time
import types as _types_host
from contextlib import redirect_stdout

# 2.0.4 P0-1：严格模块白名单（取代黑名单）。
# 只放行纯数学 / 时间 / JSON / 正则 / 集合 / 安全字符串模块；
# _io / codecs / _socket / posix / os / sys / zipfile / smtplib / ctypes / subprocess 等一律拒绝。
ALLOWED_MODULES = frozenset({
    "math", "cmath", "time", "json", "re", "collections", "itertools", "functools",
    "statistics", "datetime", "decimal", "fractions", "heapq", "bisect",
    "string", "textwrap", "unicodedata",
})

DENIED_BUILTINS = {
    "open", "exec", "eval", "compile", "globals", "locals", "getattr", "setattr",
    "delattr", "input", "breakpoint", "exit", "quit", "help", "memoryview",
    "vars", "__import__", "type", "object", "super", "classmethod", "staticmethod",
    "property", "dir", "id", "repr", "format", "hash", "issubclass",
}

# 运行时拦截：源码里出现这些属性名直接拒绝（不可通过注释绕过，因为已在 AST 解析后）
DENIED_DUNDER = (
    "__class__", "__subclasses__", "__mro__", "__bases__", "__base__", "__globals__",
    "__builtins__", "__dict__", "__getattribute__", "__getattr__", "__code__",
    "__closure__", "__loader__", "__spec__", "__reduce__", "__reduce_ex__",
    "__init__", "__new__", "__format__", "__init_subclass__", "__set_name__",
)

# 反射内省链上的内置函数/属性：即便通过别名拿到也直接拒绝（AST 级）
DENIED_REFLECTION_NAMES = frozenset(
    ("getattr", "setattr", "delattr", "vars", "dir", "id", "type", "object",
     "super", "classmethod", "staticmethod", "property", "format", "repr",
     # string.Formatter / get_field 是 str.format 内省逃逸的等价入口
     "Formatter", "get_field")
)

# 2.0.5 P0-1：模块子属性逃逸链上的属性名（AST 级先拦一层，运行时代理再兜底）
DENIED_MODULE_ATTRS = frozenset((
    "sys", "_sys", "modules", "__builtins__", "builtins", "codecs", "_io", "io",
    "operator", "subprocess", "ctypes", "socket", "posix", "importlib", "os",
    "open", "eval", "exec",
))


class _SandboxTimeout(Exception):
    pass


class _SanitizedModule:
    """净化后的模块代理：只暴露模块的真实公开属性，绝不暴露任何模块对象或下划线属性。"""

    __slots__ = ("_shadow_name", "_shadow_attrs", "_shadow_blocked")

    def __init__(self, name, attrs, blocked):
        object.__setattr__(self, "_shadow_name", name)
        object.__setattr__(self, "_shadow_attrs", attrs)
        object.__setattr__(self, "_shadow_blocked", blocked)

    def __getattribute__(self, item):
        if item.startswith("_"):
            raise PermissionError("沙箱禁止访问模块私有/反射属性")
        attrs = object.__getattribute__(self, "_shadow_attrs")
        if item in attrs:
            return attrs[item]
        blocked = object.__getattribute__(self, "_shadow_blocked")
        if item in blocked:
            raise PermissionError("沙箱禁止访问子模块对象：" + item)
        raise AttributeError("模块未导出属性：" + item)

    def __repr__(self):
        return "<sanitized module '%s'>" % object.__getattribute__(self, "_shadow_name")


_MODULE_CACHE = {}

# 2.1.1 P1-4：sleep 硬上限 0.1 秒。长时间睡眠会占满解释器线程并阻塞 Kotlin 侧超时回收。
SLEEP_LIMIT_SECONDS = 0.1


def _guarded_sleep(seconds):
    try:
        value = float(seconds)
    except Exception:
        raise TypeError("sleep 参数必须是数字")
    if value < 0:
        raise ValueError("sleep 时长不能为负")
    if value > SLEEP_LIMIT_SECONDS:
        raise PermissionError("沙箱禁止 time.sleep 超过 %ss（实际 %ss）" % (SLEEP_LIMIT_SECONDS, value))
    return time.sleep(value)


def _sanitize_module(module):
    """剥离并代理净化模块命名空间：模块对象一律不导出，下划线属性一律不导出。"""
    name = getattr(module, "__name__", "module")
    cached = _MODULE_CACHE.get(name)
    if cached is not None:
        return cached
    attrs = {}
    blocked = set()
    for attr in dir(module):
        if attr.startswith("_"):
            continue
        try:
            value = getattr(module, attr)
        except Exception:
            continue
        if isinstance(value, _types_host.ModuleType):
            # 关键：子模块对象绝不导出，日后访问直接 PermissionError
            blocked.add(attr)
            continue
        attrs[attr] = value
    if name == "time":
        # 运行时兜底：即便静态检查漏掉，真实 sleep 也会被钳制
        attrs["sleep"] = _guarded_sleep
    proxy = _SanitizedModule(name, attrs, frozenset(blocked))
    _MODULE_CACHE[name] = proxy
    return proxy


def _safe_builtins():
    safe = {}
    for name in dir(builtins):
        if name.startswith("_") or name in DENIED_BUILTINS:
            continue
        value = getattr(builtins, name)
        if isinstance(value, _types_host.ModuleType):
            continue
        safe[name] = value

    real_import = builtins.__import__

    def guarded_import(name, globals=None, locals=None, fromlist=(), level=0):
        root = name.split(".")[0]
        if "." in name:
            raise PermissionError("沙箱禁止导入子模块： " + name)
        if root not in ALLOWED_MODULES:
            raise PermissionError("沙箱仅允许白名单模块，禁止导入: " + name)
        return _sanitize_module(real_import(name, globals, locals, fromlist, level))

    safe["__import__"] = guarded_import
    safe["print"] = print
    safe["len"] = len
    safe["range"] = range
    safe["sum"] = sum
    safe["min"] = min
    safe["max"] = max
    safe["sorted"] = sorted
    safe["enumerate"] = enumerate
    safe["zip"] = zip
    safe["abs"] = abs
    safe["round"] = round
    safe["int"] = int
    safe["float"] = float
    safe["str"] = str
    safe["bool"] = bool
    safe["list"] = list
    safe["dict"] = dict
    safe["set"] = set
    safe["tuple"] = tuple
    safe["isinstance"] = isinstance
    safe["Exception"] = Exception
    safe["ValueError"] = ValueError
    safe["TypeError"] = TypeError
    safe["KeyError"] = KeyError
    safe["IndexError"] = IndexError
    safe["ZeroDivisionError"] = ZeroDivisionError
    safe["True"] = True
    safe["False"] = False
    safe["None"] = None
    return safe


def run(code, timeout_ms=2000, max_steps=200000):
    """在受限命名空间中执行脚本，返回 JSON 字符串。"""
    started = time.monotonic()
    output = io.StringIO()
    steps = [0]
    deadline = started + max(0.05, timeout_ms / 1000.0)

    def tracer(frame, event, arg):
        steps[0] += 1
        if steps[0] > max_steps:
            raise _SandboxTimeout("步数超限（>%d）" % max_steps)
        if time.monotonic() > deadline:
            raise _SandboxTimeout("执行超时（>%dms）" % timeout_ms)
        return tracer

    namespace = {
        "__builtins__": _safe_builtins(),
        "__name__": "__shadow__",
        # 注入的预置模块同样必须是净化后的代理，绝不是真实模块对象
        "math": _sanitize_module(_math_host),
        "json": _sanitize_module(json),
        "re": _sanitize_module(_re_host),
    }
    ok = True
    error = ""
    try:
        with redirect_stdout(output):
            import sys as _sys

            # P0-7：编译前做 AST 级内省拦截，注释与字符串不影响判断
            tree = ast.parse(code)
            for node in ast.walk(tree):
                # 2.0.3 P0-1：{0.__class__} 这类逃逸只能经 str.format / format_map 落地，直接拒绝
                if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) \
                        and node.func.attr in ("format", "format_map"):
                    raise PermissionError("禁止使用 str.%s 格式化内省" % node.func.attr)
                # 2.1.1 P1-4：静态拦截超长 sleep 常量（运行时另有 _guarded_sleep 兜底）
                if isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute) \
                        and node.func.attr == "sleep" and node.args:
                    first = node.args[0]
                    if isinstance(first, ast.Constant) and isinstance(first.value, (int, float)) \
                            and not isinstance(first.value, bool) \
                            and first.value > SLEEP_LIMIT_SECONDS:
                        raise PermissionError("禁止 sleep 超过 %ss" % SLEEP_LIMIT_SECONDS)
                if isinstance(node, ast.Attribute) and node.attr in DENIED_DUNDER:
                    raise PermissionError("禁止访问内省属性：" + node.attr)
                # 2.0.4 P0-1：string.Formatter / Formatter.get_field 等反射属性一并拒绝
                if isinstance(node, ast.Attribute) and node.attr in DENIED_REFLECTION_NAMES:
                    raise PermissionError("禁止访问反射属性：" + node.attr)
                # 任何双下划线属性访问都视为内省（覆盖 __globals__ 之外的未知 dunder）
                if isinstance(node, ast.Attribute) and node.attr.startswith("__"):
                    raise PermissionError("禁止访问双下划线属性：" + node.attr)
                # 2.0.5 P0-1：模块子属性逃逸链（statistics.sys / collections._sys / json.codecs…）
                if isinstance(node, ast.Attribute) and node.attr in DENIED_MODULE_ATTRS:
                    raise PermissionError("禁止访问模块子属性逃逸链：" + node.attr)
                if isinstance(node, ast.Name) and node.id in DENIED_DUNDER:
                    raise PermissionError("禁止使用内省名称：" + node.id)
                if isinstance(node, ast.Name) and node.id in DENIED_REFLECTION_NAMES:
                    raise PermissionError("禁止使用反射基元：" + node.id)
                # 字符串里出现 {0.__class__} / {0.__globals__} 也拒绝（静态格式化串）
                if isinstance(node, ast.Constant) and isinstance(node.value, str) \
                        and ("{." in node.value or "__class__" in node.value
                             or "__globals__" in node.value or "__builtins__" in node.value):
                    raise PermissionError("禁止在格式化串中包含内省访问")

            previous = _sys.gettrace()
            _sys.settrace(tracer)
            try:
                compiled = compile(tree, "<shadow>", "exec")
                exec(compiled, namespace)
            finally:
                _sys.settrace(previous)
    except _SandboxTimeout as exc:
        ok = False
        error = str(exc)
    except PermissionError as exc:
        ok = False
        error = "越权操作被拦截：" + str(exc)
    except SyntaxError as exc:
        ok = False
        error = "语法错误：第 %s 行 %s" % (exc.lineno, exc.msg)
    except Exception as exc:
        ok = False
        error = "%s: %s" % (exc.__class__.__name__, exc)
    elapsed_ms = int((time.monotonic() - started) * 1000)
    return json.dumps(
        {
            "ok": ok,
            "output": output.getvalue()[-6000:],
            "error": error,
            "elapsed_ms": elapsed_ms,
            "steps": steps[0],
        },
        ensure_ascii=False,
    )
