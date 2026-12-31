#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""物理纯净镜像重打后，一次刷新全链路校验摘要（VACUUM → 字节/SHA → manifest/CI/单测/文档）。

旧摘要从 system_mirror_manifest.json 动态读取，不在脚本里钉死，可重复执行。
用法：python3 scripts/refresh_pure_mirror.py <mirror.so>
"""
import hashlib, json, os, sqlite3, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def sha256(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(4 * 1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def main():
    path = sys.argv[1]
    con = sqlite3.connect(path)
    con.execute('VACUUM')
    con.close()
    size = os.path.getsize(path)
    sha = sha256(path)
    b = str(size)
    bun = f'{size:_}L'
    bcom = f'{size:,}'
    manifest_path = ROOT / 'app/src/main/assets/system_mirror_manifest.json'
    old = json.loads(manifest_path.read_text(encoding='utf-8'))
    old_size, old_sha = old['bytes'], old['sha256']
    old_forms = [str(old_size), f'{old_size:_}', f'{old_size:,}']
    replaced = {}

    def patch(rel, fn):
        p = ROOT / rel
        s = p.read_text(encoding='utf-8')
        o = s
        s = fn(s)
        if s != o:
            p.write_text(s, encoding='utf-8')
            replaced[rel] = 1

    def swap(s):
        for f in old_forms:
            s = s.replace(f, b)
        return s.replace(old_sha, sha)

    patch('app/src/main/assets/system_mirror_manifest.json',
          lambda s: json.dumps({**json.loads(s), 'bytes': size, 'mb': round(size / 1048576, 1), 'sha256': sha},
                               ensure_ascii=False, indent=2) + '\n')
    patch('.github/workflows/official-ci-release.yml', swap)
    patch('app/src/main/java/com/shadow/allthings/omni/OmniGold100kEngine.kt',
          lambda s: swap(s).replace(f'EXPECTED_MIRROR_BYTES = {b}L', f'EXPECTED_MIRROR_BYTES = {bun}')
                           .replace(f'EXPECTED_MIRROR_BYTES == {b}L', f'EXPECTED_MIRROR_BYTES == {bun}')
                           .replace(f'{b} 字节完整校验通过', f'{bcom} 字节完整校验通过')
                           .replace(f'{b} 字节系统镜像', f'{bcom} 字节系统镜像'))
    for rel in ['app/src/test/java/com/shadow/allthings/WanboRelease5100Test.kt',
                'app/src/test/java/com/shadow/allthings/WanboOmni50000Test.kt',
                'app/src/test/java/com/shadow/allthings/Ultra1168Test.kt']:
        patch(rel, lambda s: swap(s).replace(f'{b}L', bun))
    patch('README.md', lambda s: swap(s).replace(f'{b} 字节', f'{bcom} 字节'))
    patch('docs/开源组件选型清单.md', lambda s: swap(s).replace(f'{b} 字节', f'{bcom} 字节'))
    print(json.dumps({'bytes': size, 'sha256': sha, 'replaced': list(replaced)}, ensure_ascii=False))


if __name__ == '__main__':
    main()
