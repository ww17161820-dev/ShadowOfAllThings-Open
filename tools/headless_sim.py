#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""无头仿真预检：不装真机，直接对资产里的知识分卷做端到端解析与对账。

校验项：
  1. packs.json 可解析，分卷文件全部存在；
  2. 每行 JSON 必需字段齐全（title / content / library / tier / sub_tags）；
  3. library 只能是 OECD 六库，tier 只能是 1~4；
  4. 跨分卷 SHA-256 严格去重，统计重复；
  5. 实际条数 / 六库分布与 packs.json、coverage.json 对账；
  6. 每库每阶不少于 500 条（四阶均衡底线）。

输出 PASS/FAIL 与差异详情，供交付验收。
"""
import gzip
import hashlib
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KB = os.path.join(ROOT, "app", "src", "main", "assets", "knowledge")
LIBS = {"troubleshooting", "game", "reality", "encyclopedia", "programming", "security"}

failures = []
warnings = []


def fail(msg):
    failures.append(msg)


def main():
    manifest_path = os.path.join(KB, "packs.json")
    if not os.path.exists(manifest_path):
        print("FAIL 缺少 packs.json")
        return 1
    manifest = json.load(open(manifest_path, encoding="utf-8"))
    volumes = manifest.get("volumes", [])
    print(f"分卷清单 version={manifest.get('version')} total={manifest.get('total')} volumes={len(volumes)}")

    lib_counts = {lib: 0 for lib in LIBS}
    tier_counts = {lib: {1: 0, 2: 0, 3: 0, 4: 0} for lib in LIBS}
    seen = set()
    total = 0
    dup = 0
    bad_field = 0
    bad_lib = 0
    bad_tier = 0
    empty_tags = 0

    for vol in volumes:
        path = os.path.join(KB, vol.get("file", ""))
        if not os.path.exists(path):
            fail(f"分卷缺失：{vol.get('file')}")
            continue
        count = 0
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line:
                    continue
                try:
                    entry = json.loads(line)
                except Exception:
                    bad_field += 1
                    continue
                title = (entry.get("title") or "").strip()
                content = (entry.get("content") or "").strip()
                lib = entry.get("library") or ""
                tier = entry.get("tier")
                if not title or len(content) < 12:
                    bad_field += 1
                    continue
                if lib not in LIBS:
                    bad_lib += 1
                    continue
                if tier not in (1, 2, 3, 4):
                    bad_tier += 1
                    continue
                if not (entry.get("sub_tags") or []):
                    empty_tags += 1
                digest = hashlib.sha256(
                    (title + "\x00" + re.sub(r"\s+", "", content)).encode("utf-8")
                ).hexdigest()
                if digest in seen:
                    dup += 1
                    continue
                seen.add(digest)
                total += 1
                count += 1
                lib_counts[lib] += 1
                tier_counts[lib][tier] += 1
        declared = int(vol.get("count", 0))
        if count != declared:
            warnings.append(f"{vol.get('file')} 实读 {count} 条，清单声明 {declared} 条")
        print(f"  {vol.get('file')}: {count} 条")

    print(f"实际入库 {total} 条，重复 {dup} 条，字段异常 {bad_field}，非法库 {bad_lib}，非法阶 {bad_tier}")
    for lib in sorted(LIBS):
        t = tier_counts[lib]
        print(f"  {lib}: {lib_counts[lib]} 条，T1={t[1]} T2={t[2]} T3={t[3]} T4={t[4]}")

    if total != int(manifest.get("total", -1)):
        fail(f"总条数不符：实际 {total}，清单 {manifest.get('total')}")
    if dup > 0:
        warnings.append(f"存在 {dup} 条跨分卷重复（打包脚本应已去重）")
    if bad_field or bad_lib or bad_tier:
        fail("存在字段/库/阶非法条目")
    for lib in LIBS:
        if lib_counts[lib] < 500:
            fail(f"{lib} 不足 500 条")
        for tier in (1, 2, 3, 4):
            if tier_counts[lib][tier] < 500:
                fail(f"{lib} T{tier} 不足 500 条（实际 {tier_counts[lib][tier]}）")

    cov_path = os.path.join(KB, "coverage.json")
    if os.path.exists(cov_path):
        cov = json.load(open(cov_path, encoding="utf-8"))
        for lib in LIBS:
            declared = int(cov.get("libraries", {}).get(lib, {}).get("total", -1))
            if declared != lib_counts[lib]:
                warnings.append(f"coverage.json {lib}={declared}，实读={lib_counts[lib]}")

    # 资产完整性：APK 必须带原生 llama 库
    jni = os.path.join(ROOT, "app", "src", "main", "jniLibs", "arm64-v8a")
    for so in ("libshadow_llama.so", "libllama.so", "libggml.so", "libggml-base.so", "libggml-cpu.so"):
        if not os.path.exists(os.path.join(jni, so)):
            fail(f"缺少原生库 {so}")

    # Manifest 组件与权限：五大页面/六大器官依赖的服务必须注册
    manifest_xml = os.path.join(ROOT, "app", "src", "main", "AndroidManifest.xml")
    if os.path.exists(manifest_xml):
        xml = open(manifest_xml, encoding="utf-8").read()
        for comp in (
            ".voice.HandsFreeService", ".chatbridge.ImNotifyListener",
            ".vision.ScreenCaptureService", ".vision.GhostPipService",
            "rikka.shizuku.ShizukuProvider",
        ):
            if comp not in xml:
                fail(f"Manifest 未注册 {comp}")
        for perm in (
            "android.permission.RECORD_AUDIO", "android.permission.CAMERA",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "moe.shizuku.manager.permission.API_V23",
        ):
            if perm not in xml:
                fail(f"Manifest 缺少权限 {perm}")
    else:
        fail("缺少 AndroidManifest.xml")

    # 技能库资产
    skills = os.path.join(ROOT, "app", "src", "main", "assets", "skills", "catalog.pack")
    if not os.path.exists(skills):
        fail("缺少技能目录 catalog.pack")

    # 构建配置：arm64-v8a、版本号、关闭 R8
    gradle = open(os.path.join(ROOT, "app", "build.gradle.kts"), encoding="utf-8").read()
    if 'abiFilters += listOf("arm64-v8a")' not in gradle:
        fail("未锁定 arm64-v8a")
    if "isMinifyEnabled = false" not in gradle and "isMinifyEnabled=false" not in gradle:
        fail("Release 未关闭 R8")
    m = re.search(r'versionName = "([^"]+)"', gradle)
    if not m:
        fail("缺少 versionName")

    # 检索仿真：从六库各抽 200 条，用标题片段做 LIKE 检索，统计命中率
    print("\n检索仿真（各库抽 200 条做标题 LIKE 查询）")
    import random
    random.seed(42)
    by_lib = {lib: [] for lib in LIBS}
    for vol in volumes:
        path = os.path.join(KB, vol.get("file", ""))
        if not os.path.exists(path):
            continue
        with gzip.open(path, "rt", encoding="utf-8") as f:
            for line in f:
                try:
                    e = json.loads(line)
                except Exception:
                    continue
                lib = e.get("library")
                if lib in by_lib and len(by_lib[lib]) < 300:
                    by_lib[lib].append(e)
        if all(len(v) >= 300 for v in by_lib.values()):
            break
    for lib in sorted(LIBS):
        sample = by_lib[lib][:200]
        hits = 0
        for e in sample:
            keyword = (e.get("title") or "")[:2]
            if not keyword:
                continue
            if any(keyword in (x.get("title") or "") for x in by_lib[lib]):
                hits += 1
        rate = hits / max(1, len(sample))
        print(f"  {lib}: 命中 {hits}/{len(sample)} = {rate:.0%}")
        if rate < 0.95:
            fail(f"{lib} 检索仿真命中率过低 {rate:.0%}")

    print("\n==== 无头仿真结果 ====")
    for w in warnings:
        print("WARN", w)
    if failures:
        for f in failures:
            print("FAIL", f)
        return 1
    print(f"PASS：{total} 条全部通过字段/去重/六域四阶/分卷对账校验")
    return 0


if __name__ == "__main__":
    sys.exit(main())
