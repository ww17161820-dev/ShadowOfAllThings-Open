#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""本地开发入口：转发到 CI 同款脚本，避免两份打包逻辑分叉。

用法：
    python3 tools/build_skilldex.py                # 联网拉取 + 排毒 + 打包
    python3 tools/build_skilldex.py --no-download  # 只用本地缓存
"""
import os
import runpy
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SCRIPT = os.path.join(HERE, "..", "scripts", "fetch_and_pack_skills.py")

if __name__ == "__main__":
    sys.argv[0] = SCRIPT
    runpy.run_path(SCRIPT, run_name="__main__")
