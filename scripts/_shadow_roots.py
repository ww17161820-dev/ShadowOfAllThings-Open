#!/usr/bin/env python3
"""批次 F2：多模块源码根定位工具。

源码按模块分布（app / core:* / feature:*），包名保持不变。
门禁脚本里的 `MAIN / "相对路径"` 写法保持不变，由 ModuleTree 自动在所有模块根里查找，
找不到时回退到 app 根（保持原有报错信息）。
"""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PKG = "com/shadow/allthings"


def source_roots():
    roots = []
    app = ROOT / "app/src/main/java" / PKG
    if app.is_dir():
        roots.append(app)
    for group in ("core", "feature"):
        g = ROOT / group
        if not g.is_dir():
            continue
        for m in sorted(g.iterdir()):
            for sub in ("src/main/java", "src/main/kotlin"):
                d = m / sub / PKG
                if d.is_dir():
                    roots.append(d)
    return roots


class ModuleTree:
    """把一个逻辑目录映射到所有模块下同名目录（读取优先命中，遍历取并集）。"""

    def __init__(self, roots):
        self.roots = list(roots)

    def sub(self, rel):
        return ModuleTree([r / rel for r in self.roots if (r / rel).is_dir()])

    def __truediv__(self, rel):
        for r in self.roots:
            p = r / rel
            if p.exists():
                return p
        return self.roots[0] / rel

    def rglob(self, pattern):
        out = []
        for r in self.roots:
            if r.is_dir():
                out.extend(sorted(r.rglob(pattern)))
        return out

    def glob(self, pattern):
        out = []
        for r in self.roots:
            if r.is_dir():
                out.extend(sorted(r.glob(pattern)))
        return out

    def exists(self):
        return any(r.is_dir() for r in self.roots)

    def __str__(self):
        return str(self.roots[0])


def main_roots():
    return ModuleTree(source_roots())
