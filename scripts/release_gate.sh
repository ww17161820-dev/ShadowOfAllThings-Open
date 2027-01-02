#!/usr/bin/env bash
# 《万物之影》永恒强制回归门禁 + 四同步铁律脚本（v5.1+）
# 本地四项门禁全绿才允许出包 / 上线新技能：
#   1) 全量单元测试 0 失败（含 OmniGold100kTest 100000/100000）
#   2) 四同步铁律本地三项（真实 UI 入口 / 能力总线与六器官 / 十万金标规则）
#   3) WorldMesh 0 模型铁律扫描 0 违规
#   4) 全量数据零减少校验通过
#   5) Gradle omniEternalGate 复核
# 第 4 条（GitHub 私人仓库同步）由 --verify-remote 通过 GitHub API 实测复核：
#   GH_TOKEN=... ./scripts/release_gate.sh --verify-remote
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="$(pwd)"
VERIFY_REMOTE=0
for arg in "$@"; do
  case "$arg" in
    --verify-remote) VERIFY_REMOTE=1 ;;
  esac
done

if [ -z "${JAVA_HOME:-}" ] && [ -d /root/.local/share/mise/installs/java/17.0.21 ]; then
  export JAVA_HOME=/root/.local/share/mise/installs/java/17.0.21
fi
if [ -z "${ANDROID_HOME:-}" ] && [ -d /workspace/.android-sdk ]; then
  export ANDROID_HOME=/workspace/.android-sdk
fi

# 唯一版本源：从 app/build.gradle.kts 读取，环境变量可覆盖（CI 由 Resolve version 步骤注入）
SHADOW_VERSION_CODE="${SHADOW_VERSION_CODE:-$(sed -n 's/.*versionCode = \([0-9][0-9]*\).*/\1/p' app/build.gradle.kts | head -1)}"
SHADOW_VERSION_NAME="${SHADOW_VERSION_NAME:-$(sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' app/build.gradle.kts | head -1)}"
export SHADOW_VERSION_CODE SHADOW_VERSION_NAME
echo "版本源：versionCode=$SHADOW_VERSION_CODE versionName=$SHADOW_VERSION_NAME"

echo "=== [1/5] 全量单元测试 + 100,000 题金标（OmniGold100kTest / WanboRelease5100Test） ==="
./gradlew :app:testDebugUnitTest --console=plain --no-daemon --no-build-cache

echo "=== [1b/5] 纯 C11 原生内核主机对账（Qwen2 + Gemma3 逐元素） ==="
if command -v gcc >/dev/null 2>&1; then
  CPP_DIR="$ROOT/app/src/main/cpp/shadow_llama"
  TESTS_DIR="$CPP_DIR/tests"
  python3 "$TESTS_DIR/make_tiny_gguf.py"
  python3 "$TESTS_DIR/make_tiny_gemma.py"
  gcc -std=c11 -O2 -I"$CPP_DIR" "$TESTS_DIR/host_test.c" \
    "$CPP_DIR/gguf_file.c" "$CPP_DIR/qwen_tokenizer.c" "$CPP_DIR/qwen_decode.c" -lm -o /tmp/shadow_host_test
  gcc -std=c11 -O2 -I"$CPP_DIR" "$TESTS_DIR/host_test_gemma.c" \
    "$CPP_DIR/gguf_file.c" "$CPP_DIR/qwen_tokenizer.c" "$CPP_DIR/qwen_decode.c" -lm -o /tmp/host_test_gemma
  /tmp/shadow_host_test "$TESTS_DIR/tiny_qwen.gguf" | tee /tmp/host_qwen.log
  /tmp/host_test_gemma "$TESTS_DIR/tiny_gemma.gguf" "$TESTS_DIR/tiny_gemma_expect.txt" | tee /tmp/host_gemma.log
  grep -q "^PASS" /tmp/host_gemma.log || { echo "Gemma3 主机对账未通过"; exit 1; }
else
  echo "SKIP: 无 gcc，跳过主机对账（CI 上必须执行）"
fi

python3 - <<'PY'
import pathlib, sys, xml.etree.ElementTree as ET
root = pathlib.Path('app/build/test-results/testDebugUnitTest')
assert root.is_dir(), f'缺少单测报告目录: {root}'
xmls = sorted(root.glob('TEST-*.xml'))
assert xmls, '单测报告为空'
tests = failures = errors = skipped = 0
gold_ok = release_ok = compose_ui_ok = False
compose_cases = set()
required_compose_cases = {
    '全身机甲真实渲染且点击反应堆切换议会圆桌',
    '功能中心真实点击语音自检与抽考十万题并刷新屏幕结果',
    '功能中心真实点击十万金标自测100k并显示通过',
    '功能中心六器官健康诊断真实按钮点击与联动',
    '五页真实挂载并切页无崩溃且显示唯一状态条',
    '大白话发消息口语理解_思考推理_六器官联动与真实点击',
}
for f in xmls:
    tree = ET.parse(f)
    suite = tree.getroot()
    if suite.tag != 'testsuite':
        continue
    t = int(suite.attrib.get('tests', 0))
    fa = int(suite.attrib.get('failures', 0))
    er = int(suite.attrib.get('errors', 0))
    sk = int(suite.attrib.get('skipped', 0))
    tests += t; failures += fa; errors += er; skipped += sk
    for tc in suite.iter('testcase'):
        cls = tc.attrib.get('classname', '')
        name = tc.attrib.get('name', '')
        if 'OmniGold100kTest' in cls and '100000' in name and fa == 0 and er == 0:
            gold_ok = True
        if 'WanboRelease5100Test' in cls:
            release_ok = True
        if 'ComposeUiClickSyncTest' in cls and fa == 0 and er == 0:
            compose_ui_ok = True
            compose_cases.add(name)
assert failures == 0 and errors == 0, f'单测未通过: failures={failures} errors={errors}'
assert gold_ok, '未发现 OmniGold100kTest 100,000/100,000 通过报告'
assert release_ok, '未发现 WanboRelease5100Test 发布门禁报告'
assert compose_ui_ok, '未发现 ComposeUiClickSyncTest 页面渲染与模拟点击测试通过报告'
missing_cases = sorted(required_compose_cases - compose_cases)
assert not missing_cases, f'ComposeUiClickSyncTest 缺少关键真人交互用例: {missing_cases}'
print(f'OK 单测 {tests} 项，失败 {failures}，错误 {errors}，跳过 {skipped}；十万金标 / 发布门禁 / Compose 真人交互 {len(compose_cases)} 项通过')
PY

echo "=== [1c/5] 五页对标 / 活代码 / 影子意识本体 / 操作小窗镜像同步 / 纯视觉回落 五道静态门禁 ==="
python3 scripts/check_page_parity.py
python3 scripts/check_live_wiring.py
python3 scripts/check_conscious_agent.py
python3 scripts/check_operation_window.py
python3 scripts/check_visual_fallback.py
python3 scripts/check_module_graph.py

echo "=== [1d/5] 公开可复现离线能力基准（capability coverage，非在线任务成功率） ==="
python3 scripts/offline_bench.py

echo "=== [2/5] 四同步铁律本地校验（真实 UI 入口 / 能力总线与六器官 / 十万金标规则） ==="
python3 - <<'PY'
import pathlib, re
main = pathlib.Path('app/src/main/java/com/shadow/allthings')
pages = ['SubjectScreen.kt', 'BrowserScreen.kt', 'LinkScreen.kt', 'KnowledgeScreen.kt', 'ArsenalScreen.kt']
# 批次 F4：五页全部迁入 :feature:* 独立单页模块，app/ui/pages 已清空
feature_dirs = [pathlib.Path('feature') / m / 'src/main/java/com/shadow/feature' / m for m in ('browser', 'link', 'knowledge', 'subject', 'arsenal')]
for p in pages:
    assert any((d / p).is_file() for d in feature_dirs), f'缺少页面 {p}'
panel = (main / 'ui/components/FunctionCenterPanel.kt').read_text(encoding='utf-8')
vm = (main / 'ui/ShadowViewModel.kt').read_text(encoding='utf-8')
subject = (main / 'ui/SubjectRoute.kt').read_text(encoding='utf-8') + pathlib.Path('feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt').read_text(encoding='utf-8')
apex = (main / 'ui/components/ApexMechaCore.kt').read_text(encoding='utf-8')
deck = (main / 'ui/components/CapabilityDeck.kt').read_text(encoding='utf-8')
actions = {
    'digital.refresh': 'refreshDigitalHumanUi',
    'digital.organ_diagnose': 'runDigitalOrganDiagnosis',
    'voice.prosody_self_check': 'runNaturalVoiceSelfCheck',
    'gold.self_test_100k': 'runGoldSelfTestUi',
    'gold.draw_10': 'runGoldDrawUi',
    'gold.draw_50': 'runGoldDrawUi',
    'digital.acceptance_entry': 'runDeviceAcceptance',
    'digital.back_chat': 'switchPage',
}
for aid, method in actions.items():
    assert re.search(r'actionId\s*=\s*"' + re.escape(aid) + r'"[\s\S]{0,320}?vm\.' + re.escape(method) + r'\s*\(', panel), f'UI 按钮未真实绑定 {aid} -> {method}'
    assert f'fun {method}(' in vm, f'ViewModel 缺少方法 {method}'
engine_tokens = {
    'refreshDigitalHumanUi': 'OmniCapabilityFabric.status()',
    'runDigitalOrganDiagnosis': 'diagnoseAll(',
    'runNaturalVoiceSelfCheck': 'planUtterance(',
    'runGoldSelfTestUi': 'OmniGold100kEngine.runAll()',
    'runGoldDrawUi': 'OmniGold100kEngine.drawAndCheck(',
}
for method, token in engine_tokens.items():
    idx = vm.find(f'fun {method}(')
    assert idx >= 0, f'ViewModel 缺少 {method}'
    block = vm[idx:idx + 3500]
    assert token in block, f'{method} 未调用真实引擎 {token}'
assert 'FunctionCategory("digital"' in panel and 'DigitalCategory(vm, onClose)' in panel
for token in ['十万金标自测', '抽考十万题', '六器官', '拟人语音']:
    assert token in panel, f'功能中心缺少真实入口文案 {token}'
assert 'onOpenDigital' in subject and 'universeCategory = "digital"' in subject
assert '金标自检' in apex and 'onOpenDigital()' in apex
assert 'OmniCapabilityFabric.status()' in deck and '十万金标入口' in deck
assert 'getSharedPreferences("omni_gold_ui"' in vm and 'fun saveGoldUiState(' in vm
for p in (main / 'ui').rglob('*.kt'):
    t = p.read_text(encoding='utf-8')
    assert not re.search(r'onClick\s*=\s*\{\s*\}', t), f'存在空 onClick: {p}'
    assert not re.search(r'TODO\(|待实现功能|占位页面|假按钮', t), f'存在占位/假按钮: {p}'
rules = pathlib.Path('.trae/rules/omni-four-sync.md')
assert rules.is_file() and '四同步铁律' in rules.read_text(encoding='utf-8')
assert '四同步铁律' in pathlib.Path('AGENTS.md').read_text(encoding='utf-8')
engine = (main / 'omni/OmniGold100kEngine.kt').read_text(encoding='utf-8')
assert 'FourSyncPolicy' in engine and 'TOTAL_QUESTIONS = 100_000' in engine
assert 'FourSyncPolicy' in pathlib.Path('app/src/test/java/com/shadow/allthings/WanboRelease5100Test.kt').read_text(encoding='utf-8')
script = pathlib.Path('scripts/release_gate.sh').read_text(encoding='utf-8')
assert '--verify-remote' in script and 'api.github.com' in script
# 行业对标真实入口：武器库-审计页「行业对标覆盖自检」必须真的绑到引擎
assert 'fun runIndustryCoverageAudit(' in vm, 'ViewModel 缺少 runIndustryCoverageAudit'
arsenal_ctrl = pathlib.Path('app/src/main/java/com/shadow/allthings/ui/controllers/ArsenalPageController.kt').read_text(encoding='utf-8')
assert 'IndustryCoverageAudit.run(' in arsenal_ctrl, 'runIndustryCoverageAudit 未调用真实引擎'
arsenal = pathlib.Path('feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt').read_text(encoding='utf-8')
assert 'runIndustryCoverageAudit()' in arsenal and 'GB/T 4754' in arsenal, '审计页缺少行业对标自检真实按钮'
assert pathlib.Path('app/src/main/assets/industry/industry_coverage.json').is_file(), '缺少行业映射资产'
print('OK 四同步铁律本地三项：8 个 UI 真实动作闭环；能力总线/六器官/十万金标规则已接线；行业对标 97 大类自检已接线；规则与发布脚本已固化；GitHub=REMOTE_PENDING')
PY

echo "=== [3/5] WorldMesh 0 模型铁律扫描 ==="
python3 - <<'PY'
import pathlib, re
wm = pathlib.Path('app/src/main/java/com/shadow/allthings/living/WorldMesh.kt').read_text(encoding='utf-8')
m = re.search(r'val forbiddenTokens: List<String> = listOf\((.*?)\n\s*\)', wm, re.S)
assert m, '未解析到 forbiddenTokens'
tokens = re.findall(r'"([^"]+)"', m.group(1))
assert len(tokens) >= 12, f'铁律令牌数量异常: {len(tokens)}'
violations = []
main = pathlib.Path('app/src/main/java')
# 批次 F2：源码按模块分布（app / core:* / feature:*），铁律扫描覆盖全部模块
roots = [main] + [d for d in pathlib.Path('core').glob('*/src/main/*') if d.is_dir()] + [d for d in pathlib.Path('feature').glob('*/src/main/*') if d.is_dir()]
scan_files = []
for r in roots:
    scan_files += list(r.rglob('*.kt')) + list(r.rglob('*.java'))
for p in scan_files:
    if p.name == 'WorldMesh.kt':
        continue
    text = p.read_text(encoding='utf-8', errors='ignore').lower()
    for tok in tokens:
        if tok.lower() in text:
            violations.append(f'{p}: {tok}')
for rel in ['app/build.gradle.kts', 'build.gradle.kts']:
    p = pathlib.Path(rel)
    if p.is_file():
        text = p.read_text(encoding='utf-8', errors='ignore').lower()
        for tok in tokens:
            if tok.lower() in text:
                violations.append(f'{p}: {tok}')
assert not violations, '0 模型铁律违规: ' + '; '.join(violations[:10])
print(f'OK 0 模型铁律扫描 {len(tokens)} 个禁用令牌，0 违规')
PY

echo "=== [4/5] 数据零减少与冻结口径校验 ==="
python3 - <<'PY'
import json, os, pathlib
mirror = pathlib.Path('app/src/main/jniLibs/arm64-v8a/libshadow_system_ro.so')
assert mirror.is_file(), '缺少系统镜像'
size = mirror.stat().st_size
expected = json.loads(pathlib.Path('app/src/main/assets/system_mirror_manifest.json').read_text())['bytes']
assert size == expected == 1282859008, f'系统镜像字节数变化: {size} 期望 1282859008'
import hashlib as _hashlib
_h = _hashlib.sha256()
with mirror.open('rb') as _f:
    for _chunk in iter(lambda: _f.read(8 * 1024 * 1024), b''):
        _h.update(_chunk)
assert _h.hexdigest() == 'e59aa813484990a451d9e4a19b203736aa2af10561143f72a66ec9e04600900d', '系统镜像 SHA-256 不符'
src_manifest = json.loads(pathlib.Path('app/src/main/assets/system_mirror_manifest.json').read_text(encoding='utf-8'))
assert src_manifest['counts']['knowledge'] == 593775, src_manifest['counts']['knowledge']
manifest = json.loads(pathlib.Path('app/src/main/assets/knowledge/gold_manifest.json').read_text(encoding='utf-8'))
counts = manifest['counts']
assert counts['knowledge'] == 593775, counts
assert counts['knowledge'] + counts['chatbook'] == 1013775, counts
assert counts['chatbook'] == 420000, counts
assert counts['skills'] == 9581, counts
assert counts['career_cards'] == 14640, counts
ev = manifest['evidence_levels']
assert ev['verified'] + ev['authority_checked'] + ev['unverified'] == 593775
career_layers = {x['kind']: x['count'] for x in manifest['career_layers']}
assert sum(career_layers.values()) == 14640 and 'template' not in career_layers
assert sum(int(v) for v in manifest['chatbook_tags'].values()) == 420000
disciplines = json.loads(pathlib.Path('app/src/main/assets/disciplines/universal_disciplines.json').read_text(encoding='utf-8'))
items = disciplines.get('disciplines', disciplines) if isinstance(disciplines, dict) else disciplines
# 学科口径：库内记录 118 条一字节不减；官方 2022 目录口径 = 14 门类 / 117 一级学科 / 36 博专 / 31 硕专
caliber = json.loads(pathlib.Path('app/src/main/assets/disciplines/discipline_caliber_2022.json').read_text(encoding='utf-8'))
assert caliber['counts'] == {'categories': 14, 'first_level': 117, 'doctoral_professional': 36, 'master_professional': 31}, caliber['counts']
assert len(items) == 118, f'学科记录数变化（只增不减）: {len(items)}'
cats = {d.get('category') for d in items if isinstance(d, dict)}
assert len(cats) == 14, f'门类数变化: {len(cats)}'
first = caliber['first_level']
assert len(first) == 117 and len({x['code'] for x in first}) == 117, '2022 一级学科必须 117 条且代码唯一'
assert len(caliber['professional_degrees']['doctoral']) == 36, '博专必须 36 个'
assert len(caliber['professional_degrees']['master']) == 31, '硕专必须 31 个'
assert len(caliber['catalog_supplement']) == 5, '目录补录的一级学科必须 5 个'
dataset_names = {d.get('name') for d in items if isinstance(d, dict)}
legacy = caliber['legacy_mapping']
assert len(legacy) == 118, f'旧版映射必须覆盖 118 条记录：{len(legacy)}'
assert {m['legacy_name'] for m in legacy} == dataset_names, '旧版记录与 118 条镜像不闭合'
first_names = {x['name'] for x in first}
for m in legacy:
    if m['relation'] == 'to_professional':
        continue
    assert m['caliber_name'] in first_names, f"映射目标不在 2022 一级学科目录: {m['caliber_name']}"
industry = json.loads(pathlib.Path('app/src/main/assets/industry/industry_coverage.json').read_text(encoding='utf-8'))
gbt = industry['gbt_divisions']
isic = industry['isic_divisions']
assert len(industry['gbt_sections']) == 20 and len(gbt) == 97, f"GB/T 大类数量异常: {len(gbt)}"
assert len(industry['isic_sections']) == 21 and len(isic) == 88, f"ISIC Rev.4 division 数量异常: {len(isic)}"
rev5 = industry['isic_rev5_divisions']
assert len(industry['isic_rev5_sections']) == 22 and len(rev5) == 87, f"ISIC Rev.5 结构异常: {len(rev5)}"
assert industry['isic_rev5_totals']['groups'] == 258 and industry['isic_rev5_totals']['classes'] == 463
assert industry['isic_rev4_status']['superseded_by'] == 'ISIC Rev.5'
gbt_std = [s for s in industry['standards'] if s['id'] == 'GB/T 4754-2017'][0]
assert '现行有效' in gbt_std['status'] and '20253393-T-410' in gbt_std['status'], 'GB/T 4754 现行与在途修订状态未写入门禁'
assert [g['code'] for g in gbt] == [f'{i:02d}' for i in range(1, 98)], 'GB/T 大类代码不连续'
gbt_codes = {g['code'] for g in gbt}
career_bundles = set(industry['career_industries'])
assert len(career_bundles) == 18, career_bundles
for g in gbt:
    assert g['discipline'] in dataset_names, f"{g['code']} 挂接学科不存在: {g['discipline']}"
    assert g['career_industry'] in career_bundles, f"{g['code']} 职业能力包不存在: {g['career_industry']}"
    assert g['keywords'], f"{g['code']} 缺少检索关键词"
for d in isic:
    assert d['gbt'] and all(c in gbt_codes for c in d['gbt']), f"ISIC Rev.4 {d['code']} 映射的 GB/T 大类不存在"
covered = {c for d in isic for c in d['gbt']}
assert covered == gbt_codes, f'ISIC Rev.4 未覆盖全部 GB/T 大类: {sorted(gbt_codes - covered)}'
covered5 = {c for d in rev5 for c in d['gbt']}
assert covered5 == gbt_codes, f'ISIC Rev.5 未覆盖全部 GB/T 大类: {sorted(gbt_codes - covered5)}'
# 97 张行业卡：逐大类手写，SOP>=5、脚本唯一且带本类代码与执行回执
import gzip as _gzip
cards = [json.loads(line) for line in _gzip.open('app/src/main/assets/industry/industry_cards.pack', 'rt', encoding='utf-8') if line.strip()]
assert len(cards) == 97, f'行业卡必须 97 张：{len(cards)}'
assert [c['code'] for c in cards] == [f'{i:02d}' for i in range(1, 98)], '行业卡大类代码不连续'
assert len({c['title'] for c in cards}) == 97 and len({c['script'] for c in cards}) == 97, '行业卡疑似换名模板复写'
for c in cards:
    assert len(c['sop']) >= 5 and len(c['metrics']) >= 2, f"{c['code']} 行业卡 SOP/指标不足"
    assert c['code'] in c['script'] and '行业卡执行回执' in c['script'], f"{c['code']} 行业卡脚本缺少回执"
arsenal = pathlib.Path('feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt').read_text(encoding='utf-8')
assert 'IndustryCardsPanel' in arsenal and '"行业卡"' in arsenal, '武器库缺少行业卡页签/面板'
card_audit = pathlib.Path('app/src/main/java/com/shadow/allthings/omni/IndustryCardAudit.kt')
assert card_audit.is_file and 'PythonRuntime.run' in card_audit.read_text(encoding='utf-8'), '行业卡 97/97 实跑未接 PythonRuntime'
hub = pathlib.Path('app/src/main/java/com/shadow/allthings/core/GlobalUiStateHub.kt').read_text(encoding='utf-8')
for token in ['CAPABILITY_CARD_COUNT = 35', 'PRESET_SKILL_COUNT = 9581', 'SEVEN_LIBRARY_COUNT = 593775', 'ENCYCLOPEDIA_COUNT = 420000', 'CAREER_CARD_COUNT = 14640']:
    assert token in hub, f'GlobalUiStateHub 缺少 {token}'
for forbidden in ['app/src/main/assets/omni_gold_10k.json', 'app/src/main/assets/omni_gold_100k.json']:
    assert not pathlib.Path(forbidden).exists(), f'主程序 assets 含金标数据: {forbidden}'
gradle = pathlib.Path('app/build.gradle.kts').read_text(encoding='utf-8')
version_code = os.environ['SHADOW_VERSION_CODE']
version_name = os.environ['SHADOW_VERSION_NAME']
assert f'versionCode = {version_code}' in gradle and f'versionName = "{version_name}"' in gradle, \
    f'版本源不一致：gradle 中应含 {version_code}/{version_name}'
assert 'tasks.register("omniEternalGate")' in gradle and 'dependsOn("omniEternalGate")' in gradle
pages = list(pathlib.Path('app/src/main/java/com/shadow/allthings/ui/pages').glob('*.kt')) if pathlib.Path('app/src/main/java/com/shadow/allthings/ui/pages').is_dir() else []
assert (pathlib.Path('feature/browser/src/main/java/com/shadow/feature/browser/BrowserScreen.kt')).is_file(), '缺少 :feature:browser 浏览器页'
assert (pathlib.Path('feature/link/src/main/java/com/shadow/feature/link/LinkScreen.kt')).is_file(), '缺少 :feature:link 连接页'
assert (pathlib.Path('feature/knowledge/src/main/java/com/shadow/feature/knowledge/KnowledgeScreen.kt')).is_file(), '缺少 :feature:knowledge 知识库页'
assert (pathlib.Path('feature/subject/src/main/java/com/shadow/feature/subject/SubjectScreen.kt')).is_file(), '缺少 :feature:subject 互动主页页'
assert (pathlib.Path('feature/arsenal/src/main/java/com/shadow/feature/arsenal/ArsenalScreen.kt')).is_file(), '缺少 :feature:arsenal 武器库页'
assert len(pages) == 0, f'页面数量变化: app 目录应为 0（五页已全部迁入 :feature:*），实际 {len(pages)}'
print('OK 数据零减少：镜像 1,282,859,008B（e59aa813）；593,775 知识 / 420,000 百科（派生总数 1,013,775）/ 9,581 技能 / 14,640 职业卡；'
      '14 门类 118 学科记录（零删减）按 2022 目录 117 一级学科 / 36 博专 / 31 硕专 逐条映射并补录 5 条；'
      'GB/T 4754—2017 20 门类 97 大类 + ISIC Rev.5 22/87（258/463）+ Rev.4 21/88 历史交叉全覆盖；'
      '97 张逐类手写行业卡；5 页全部在 :feature:* 独立模块；主程序无金标数据文件')
PY

echo "=== [5/5] Gradle 永恒门禁任务复核 ==="
./gradlew :app:omniEternalGate --console=plain --no-daemon --no-build-cache

if [ "$VERIFY_REMOTE" -eq 1 ]; then
  echo "=== [GitHub API] 四同步第 4 条：私人仓库 main / tag / Release APK 实测复核 ==="
  python3 - <<'PY'
import json, os, pathlib, re, subprocess, sys, urllib.request
token = os.environ.get('GH_TOKEN', '').strip()
if not token:
    print('ERROR 四同步第 4 条未完成：请通过进程环境变量 GH_TOKEN 临时注入令牌（不会写入任何文件/日志）', file=sys.stderr)
    sys.exit(2)
remote = subprocess.check_output(['git', 'remote', 'get-url', 'origin'], text=True).strip()
m = re.search(r'github\.com[:/]+([^/]+)/([^/.]+)(?:\.git)?$', remote)
if not m:
    print(f'ERROR 无法解析 GitHub remote: {remote}', file=sys.stderr)
    sys.exit(3)
owner, repo = m.group(1), m.group(2)
version_name = os.environ['SHADOW_VERSION_NAME']
tag = f'v{version_name}'
apk_name = f'ShadowOfAllThings-{version_name}-arm64.apk'
apk_path = pathlib.Path('app/build/outputs/apk/release') / apk_name
assert apk_path.is_file(), f'缺少本地 APK: {apk_path}'
local_head = subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
local_tag = subprocess.check_output(['git', 'rev-parse', f'{tag}^{{}}'], text=True).strip()
assert local_head == local_tag, f'本地 HEAD {local_head[:8]} 与标签 {local_head[:8]} 不一致'
local_size = apk_path.stat().st_size
import hashlib
h = hashlib.sha256()
with apk_path.open('rb') as f:
    for chunk in iter(lambda: f.read(8 * 1024 * 1024), b''):
        h.update(chunk)
local_sha = h.hexdigest()
base = f'https://api.github.com/repos/{owner}/{repo}'
def api(path):
    req = urllib.request.Request(base + path, headers={
        'Authorization': f'Bearer {token}',
        'Accept': 'application/vnd.github+json',
        'User-Agent': 'shadow-release-gate',
        'X-GitHub-Api-Version': '2022-11-28',
    })
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read().decode('utf-8'))
ref = api('/git/ref/heads/main')
remote_head = ref['object']['sha']
assert remote_head == local_head, f'main 不同步: remote={remote_head[:8]} local={local_head[:8]}'
tref = api(f'/git/ref/tags/{tag}')
obj = tref['object']
if obj['type'] == 'tag':
    tag_obj = api(f'/git/tags/{obj["sha"]}')
    remote_tag = tag_obj['object']['sha']
else:
    remote_tag = obj['sha']
assert remote_tag == local_tag, f'tag 不同步: remote={remote_tag[:8]} local={local_tag[:8]}'
rel = api(f'/releases/tags/{tag}')
assets = rel.get('assets', [])
asset = next((a for a in assets if a.get('name') == apk_name), None)
assert asset is not None, f'Release Assets 缺少 {apk_name}；现有={[a.get("name") for a in assets]}'
assert asset.get('state') == 'uploaded', f'APK 资产未上传完成: state={asset.get("state")}'
assert int(asset.get('size', -1)) == local_size, f'APK size 不一致: remote={asset.get("size")} local={local_size}'
digest = (asset.get('digest') or '').lower()
if digest.startswith('sha256:'):
    assert digest.split(':', 1)[1] == local_sha, f'APK GitHub digest 与本地 SHA-256 不一致: {digest} != {local_sha}'
print(f'OK GitHub API 复核：{owner}/{repo} main={remote_head[:8]} tag={tag}->{remote_tag[:8]}')
print(f'OK Release {tag} Asset {apk_name}: state=uploaded size={local_size} sha256={local_sha}')
PY
  echo "=== FOUR_SYNC_REMOTE_VERIFIED ==="
else
  echo "=== REMOTE_PENDING: 运行 ./scripts/release_gate.sh --verify-remote（临时注入 GH_TOKEN）完成第 4 条复核 ==="
fi

echo "=== OMNI_ETERNAL_GATE ALL GREEN ==="
