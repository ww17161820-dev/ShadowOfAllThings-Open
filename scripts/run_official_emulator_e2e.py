#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""GitHub Actions 官方云端真实 Android 虚拟机 E2E 官方入口。

全部真机操作、考题与截图逻辑在 android_e2e.py 中实现：
- 真人考官 ↔ 数字生命博士多轮对话/插话打断/跨软件办事/定时自动化；
- 现实世界全维度实战大考：生活办事、编程排障、医学健康、金融法律、
  理工农医 118 学科公式计算、42 万对话百科、58.8 万全领域知识；
- 9581 项纯金技能检索与正文、89 项工具真实调用、14,640 职业五步 SOP 执行；
- 六器官诊断、拟人语音 ToBI 韵律、五页状态实时同步与强杀重启持久化。
"""
from __future__ import annotations

import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import android_e2e  # noqa: E402


if __name__ == "__main__":
    try:
        sys.exit(android_e2e.main())
    except Exception as e:  # noqa: BLE001
        android_e2e.log(f"E2E_EXCEPTION: {e}")
        sys.exit(1)
