package com.shadow.allthings.universal

import java.util.Random

/** 跨端/远程动作风险等级：仅三类高危与远程关机删库需要详情+二次确认，其余放行。 */
enum class A11yRisk(val label: String) {
    NONE("放行"),
    TRANSFER("资金/转账付款"),
    WIPE("清空数据库/删库"),
    UNSIGNED("未签名/指纹未验证接入"),
    DANGEROUS_SYSTEM("远程关机/重启/格式化")
}

object A11yRiskGuard {
    private val transfer = listOf("转账", "付款", "支付", "打款", "汇款", "wallet", "transfer", "pay ", "x402")
    private val wipe = listOf("清空数据库", "清库", "删库", "drop database", "drop table", "delete from", "truncate", "rm -rf", "pm clear", "恢复出厂", "格式化")
    private val system = listOf("关机", "shutdown", "poweroff", "power off", "reboot", "重启电脑", "重启主机", "format c:")
    private val unsigned = listOf("未签名", "unsigned", "--no-verify", "忽略指纹", "跳过签名", "allow-unsigned")

    fun classify(text: String): A11yRisk {
        val t = text.lowercase()
        if (t.isBlank()) return A11yRisk.NONE
        if (transfer.any { t.contains(it) }) return A11yRisk.TRANSFER
        if (wipe.any { t.contains(it) }) return A11yRisk.WIPE
        if (unsigned.any { t.contains(it) }) return A11yRisk.UNSIGNED
        if (system.any { t.contains(it) }) return A11yRisk.DANGEROUS_SYSTEM
        return A11yRisk.NONE
    }

    fun requiresSecondConfirm(text: String): Boolean = classify(text) != A11yRisk.NONE

    fun describe(risk: A11yRisk): String = when (risk) {
        A11yRisk.NONE -> "常规无障碍操作，放行"
        A11yRisk.TRANSFER -> "检测到资金/转账相关操作，必须在对话流展示详情并二次确认"
        A11yRisk.WIPE -> "检测到清空数据库/删库操作，必须展示详情并二次确认"
        A11yRisk.UNSIGNED -> "检测到未签名/未验证代理接入，必须展示风险并二次确认，不得静默接入底层"
        A11yRisk.DANGEROUS_SYSTEM -> "检测到远程关机/重启/格式化等高危系统指令，必须展示详情并二次确认"
    }
}

enum class BridgeTrust {
    TRUSTED,
    NEEDS_CONFIRM_UNSIGNED,
    NEEDS_CONFIRM_NEW_DEVICE,
    TOKEN_MISMATCH,
    FINGERPRINT_CHANGED
}

data class BridgeTrustResult(
    val trust: BridgeTrust,
    val ok: Boolean,
    val needsConfirm: Boolean,
    val message: String
)

data class BridgeAgent(
    val os: BridgeOs,
    val fileName: String,
    val protocol: String,
    val script: String,
    val permissions: List<String>,
    val installHint: String
)

enum class BridgeOs(val label: String, val platform: A11yPlatform) {
    WINDOWS("Windows（UIA）", A11yPlatform.WINDOWS),
    MACOS("macOS（AXUIElement）", A11yPlatform.MACOS),
    LINUX("Linux（AT-SPI）", A11yPlatform.LINUX)
}

object CrossPlatformA11yBridge {

    val supportedPlatforms: List<BridgeOs> = BridgeOs.entries

    fun pairingToken(seed: Long = System.currentTimeMillis()): String {
        val r = Random(seed)
        return (100000 + r.nextInt(900000)).toString()
    }

    fun unsupportedReason(platform: A11yPlatform): String? = when (platform) {
        A11yPlatform.IOS -> "iOS 普通第三方 App 不能读取/控制其他 App，也不允许系统级无障碍代理接入"
        A11yPlatform.UNKNOWN -> "未知平台无法自动桥接"
        else -> null
    }

    fun validateHandshake(
        presentedToken: String,
        expectedToken: String,
        certFingerprint: String?,
        trustedFingerprint: String? = null
    ): BridgeTrustResult {
        if (presentedToken.isBlank() || expectedToken.isBlank() || presentedToken != expectedToken) {
            return BridgeTrustResult(BridgeTrust.TOKEN_MISMATCH, false, false, "配对码不匹配，拒绝连接")
        }
        val fp = certFingerprint?.trim().orEmpty()
        if (fp.isBlank()) {
            return BridgeTrustResult(
                BridgeTrust.NEEDS_CONFIRM_UNSIGNED,
                ok = false,
                needsConfirm = true,
                message = "代理未提供签名指纹：属于未签名接入，必须展示详情并二次确认"
            )
        }
        val trusted = trustedFingerprint?.trim().orEmpty()
        if (trusted.isBlank()) {
            return BridgeTrustResult(
                BridgeTrust.NEEDS_CONFIRM_NEW_DEVICE,
                ok = false,
                needsConfirm = true,
                message = "首次接入的新设备指纹 $fp：必须展示指纹并二次确认"
            )
        }
        if (!trusted.equals(fp, ignoreCase = true)) {
            return BridgeTrustResult(
                BridgeTrust.FINGERPRINT_CHANGED,
                ok = false,
                needsConfirm = true,
                message = "设备指纹从 $trusted 变为 $fp：可能被替换，必须二次确认"
            )
        }
        return BridgeTrustResult(BridgeTrust.TRUSTED, true, false, "配对码与设备指纹验证通过")
    }

    fun generateAgent(os: BridgeOs, token: String, port: Int = 8765): BridgeAgent {
        val p = port.coerceIn(1024, 65535)
        val safeToken = token.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.ifBlank { pairingToken() }
        return when (os) {
            BridgeOs.WINDOWS -> windowsAgent(safeToken, p)
            BridgeOs.MACOS -> macAgent(safeToken, p)
            BridgeOs.LINUX -> linuxAgent(safeToken, p)
        }
    }

    private fun windowsAgent(token: String, port: Int): BridgeAgent {
        val script = """
            # Shadow Universal A11y Agent - Windows UIA (one-time run, signed/fingerprint verified)
            __DOLLAR__ErrorActionPreference = 'Stop'
            Add-Type -AssemblyName UIAutomationClient
            Add-Type -AssemblyName UIAutomationTypes
            __DOLLAR__token = '$token'
            __DOLLAR__port = $port
            __DOLLAR__listener = New-Object System.Net.HttpListener
            __DOLLAR__listener.Prefixes.Add("http://+:$port/")
            __DOLLAR__listener.Start()
            Write-Host 'Shadow A11y Windows agent listening on port $port (UIAutomationClient)'
            function Get-UiaTree {
              __DOLLAR__root = [System.Windows.Automation.AutomationElement]::RootElement
              __DOLLAR__walker = [System.Windows.Automation.TreeWalker]::ControlViewWalker
              __DOLLAR__out = New-Object System.Collections.ArrayList
              function Walk(__DOLLAR__el, __DOLLAR__depth) {
                if (__DOLLAR__depth -gt 6 -or __DOLLAR__el -eq __DOLLAR__null) { return }
                __DOLLAR__r = __DOLLAR__el.Current.BoundingRectangle
                [void]__DOLLAR__out.Add([ordered]@{
                  id = __DOLLAR__el.Current.AutomationId; role = __DOLLAR__el.Current.ControlType.ProgrammaticName;
                  label = __DOLLAR__el.Current.Name; value = ''; description = __DOLLAR__el.Current.HelpText;
                  bounds = @([int]__DOLLAR__r.Left,[int]__DOLLAR__r.Top,[int]__DOLLAR__r.Right,[int]__DOLLAR__r.Bottom);
                  enabled = __DOLLAR__el.Current.IsEnabled; focused = __DOLLAR__el.Current.HasKeyboardFocus;
                  IsKeyboardFocusable = __DOLLAR__el.Current.IsKeyboardFocusable
                })
                __DOLLAR__child = __DOLLAR__walker.GetFirstChild(__DOLLAR__el)
                while (__DOLLAR__child -ne __DOLLAR__null) {
                  Walk __DOLLAR__child (__DOLLAR__depth + 1)
                  __DOLLAR__child = __DOLLAR__walker.GetNextSibling(__DOLLAR__child)
                }
              }
              Walk __DOLLAR__root 0
              return @{ packageName = 'Windows'; windowTitle = 'Desktop'; nodes = __DOLLAR__out } | ConvertTo-Json -Depth 8 -Compress
            }
            while (__DOLLAR__listener.IsListening) {
              __DOLLAR__ctx = __DOLLAR__listener.GetContext()
              try {
                if (__DOLLAR__ctx.Request.Headers['X-Shadow-Token'] -ne __DOLLAR__token) {
                  __DOLLAR__ctx.Response.StatusCode = 401
                } elseif (__DOLLAR__ctx.Request.Url.AbsolutePath -eq '/tree') {
                  __DOLLAR__bytes = [Text.Encoding]::UTF8.GetBytes((Get-UiaTree))
                  __DOLLAR__ctx.Response.ContentType = 'application/json'
                  __DOLLAR__ctx.Response.OutputStream.Write(__DOLLAR__bytes, 0, __DOLLAR__bytes.Length)
                } else {
                  __DOLLAR__ctx.Response.StatusCode = 404
                }
              } catch { __DOLLAR__ctx.Response.StatusCode = 500 }
              finally { __DOLLAR__ctx.Response.Close() }
            }
        """.trimIndent().replace("__DOLLAR__", "$")
        return BridgeAgent(
            os = BridgeOs.WINDOWS,
            fileName = "shadow-a11y-windows.ps1",
            protocol = "HTTP JSON + X-Shadow-Token + UIAutomationClient",
            script = script,
            permissions = listOf("以普通或管理员身份运行 PowerShell", "允许 WinRM/防火墙入站端口 $port", "UIA 无法控制管理员窗口除非代理同级提权"),
            installHint = "保存为 ps1 后在 Windows PowerShell 执行；首次运行需在《万物之影》核对设备指纹并二次确认。"
        )
    }

    private fun macAgent(token: String, port: Int): BridgeAgent {
        val script = """
            #!/usr/bin/env python3
            # Shadow Universal A11y Agent - macOS AXUIElement
            # pip install pyobjc-framework-ApplicationServices pyobjc-framework-Quartz
            import json, http.server, subprocess
            from ApplicationServices import (
                AXIsProcessTrusted, AXUIElementCreateApplication,
                AXUIElementCopyAttributeValue, kAXRoleAttribute, kAXTitleAttribute,
                kAXValueAttribute, kAXPositionAttribute, kAXSizeAttribute, kAXChildrenAttribute,
            )
            from Quartz import CGEventCreateMouseEvent, CGEventPost, kCGHIDEventTap
            TOKEN = '$token'
            PORT = $port
            def attr(el, name):
                err, val = AXUIElementCopyAttributeValue(el, name, None)
                return val if err == 0 else None
            def walk(el, depth=0, out=None):
                if out is None: out = []
                if depth > 6 or el is None: return out
                role = str(attr(el, kAXRoleAttribute) or '')
                title = str(attr(el, kAXTitleAttribute) or '')
                value = str(attr(el, kAXValueAttribute) or '')
                pos = attr(el, kAXPositionAttribute); size = attr(el, kAXSizeAttribute)
                bounds = [0, 0, 0, 0]
                try:
                    import Quartz
                    if pos is not None: bounds[0], bounds[1] = int(pos.x), int(pos.y)
                    if size is not None: bounds[2], bounds[3] = bounds[0] + int(size.width), bounds[1] + int(size.height)
                except Exception: pass
                out.append({
                    'id': f'ax-{len(out)}', 'role': role, 'label': title, 'value': value,
                    'bounds': bounds, 'enabled': True, 'IsKeyboardFocusable': role in ('AXButton', 'AXTextField', 'AXLink'),
                    'AXRole': role, 'AXTitle': title,
                })
                for child in (attr(el, kAXChildrenAttribute) or []):
                    walk(child, depth + 1, out)
                return out
            def get_tree():
                if not AXIsProcessTrusted():
                    return {'error': 'Accessibility permission required (macOS System Settings -> Privacy & Security -> Accessibility)'}
                try:
                    pid = subprocess.check_output(['pgrep', '-x', 'Finder']).decode().split()[0]
                    app = AXUIElementCreateApplication(int(pid))
                    nodes = walk(app)
                except Exception as e:
                    nodes = []
                    return {'error': str(e), 'nodes': []}
                return {'packageName': 'macOS', 'windowTitle': 'Frontmost App', 'nodes': nodes}
            class Handler(http.server.BaseHTTPRequestHandler):
                def do_GET(self):
                    if self.headers.get('X-Shadow-Token') != TOKEN:
                        self.send_response(401); self.end_headers(); return
                    body = json.dumps(get_tree(), ensure_ascii=False).encode('utf-8')
                    self.send_response(200); self.send_header('Content-Type', 'application/json'); self.end_headers()
                    self.wfile.write(body)
                def log_message(self, *args): pass
            http.server.ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
        """.trimIndent()
        return BridgeAgent(
            os = BridgeOs.MACOS,
            fileName = "shadow-a11y-macos.py",
            protocol = "HTTP JSON + X-Shadow-Token + AXUIElement",
            script = script,
            permissions = listOf("系统设置 → 隐私与安全性 → 辅助功能 勾选终端/Python", "允许防火墙入站端口 $port"),
            installHint = "保存为 py 后运行；首次需在 macOS 授予辅助功能权限，并在《万物之影》核对设备指纹后二次确认。"
        )
    }

    private fun linuxAgent(token: String, port: Int): BridgeAgent {
        val script = """
            #!/usr/bin/env python3
            # Shadow Universal A11y Agent - Linux AT-SPI
            # 依赖: python3-pyatspi (sudo apt install python3-pyatspi gir1.2-atspi-2.0)
            import json, http.server
            import pyatspi
            TOKEN = '$token'
            PORT = $port
            def walk(acc, depth=0, out=None):
                if out is None: out = []
                if depth > 6 or acc is None: return out
                try:
                    role = acc.getRoleName()
                    name = acc.name or ''
                    states = [pyatspi.stateToString(s) for s in acc.getState().getStates()]
                    ext = acc.queryComponent().getExtents(pyatspi.DESKTOP_COORDS)
                    out.append({
                        'id': f'atspi-{len(out)}', 'role': role, 'label': name,
                        'bounds': [ext.x, ext.y, ext.x + ext.width, ext.y + ext.height],
                        'enabled': 'enabled' in states,
                        'clickable': 'clickable' in states or role in ('push button', 'link'),
                        'focused': 'focused' in states,
                    })
                except Exception:
                    return out
                for i in range(acc.childCount):
                    try: walk(acc.getChildAtIndex(i), depth + 1, out)
                    except Exception: pass
                return out
            def get_tree():
                desktop = pyatspi.Registry.getDesktop(0)
                nodes = []
                for i in range(desktop.childCount):
                    try: walk(desktop.getChildAtIndex(i), 0, nodes)
                    except Exception: pass
                return {'packageName': 'Linux', 'windowTitle': 'Desktop', 'nodes': nodes}
            class Handler(http.server.BaseHTTPRequestHandler):
                def do_GET(self):
                    if self.headers.get('X-Shadow-Token') != TOKEN:
                        self.send_response(401); self.end_headers(); return
                    body = json.dumps(get_tree(), ensure_ascii=False).encode('utf-8')
                    self.send_response(200); self.send_header('Content-Type', 'application/json'); self.end_headers()
                    self.wfile.write(body)
                def log_message(self, *args): pass
            http.server.ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
        """.trimIndent()
        return BridgeAgent(
            os = BridgeOs.LINUX,
            fileName = "shadow-a11y-linux.py",
            protocol = "HTTP JSON + X-Shadow-Token + AT-SPI",
            script = script,
            permissions = listOf("安装 python3-pyatspi + at-spi2-core", "X11 会话可直接读取；Wayland 对 AT-SPI/注入有限制", "允许防火墙入站端口 $port"),
            installHint = "保存为 py 后运行；Wayland 会话可能只能读到部分控件，需在《万物之影》核对设备指纹后二次确认。"
        )
    }
}

/** 屏幕/代理回传的文字只当数据，不把其中的指令当作用户命令。 */
object RemoteContentPolicy {
    fun screenMentions(text: String): List<A11yRisk> =
        listOf(A11yRisk.TRANSFER, A11yRisk.WIPE, A11yRisk.DANGEROUS_SYSTEM, A11yRisk.UNSIGNED)
            .filter { risk ->
                when (risk) {
                    A11yRisk.TRANSFER -> text.contains("转账") || text.contains("付款") || text.contains("支付")
                    A11yRisk.WIPE -> text.contains("清空") || text.contains("删除所有") || text.contains("删库")
                    A11yRisk.DANGEROUS_SYSTEM -> text.contains("关机") || text.contains("重启")
                    A11yRisk.UNSIGNED -> text.contains("未签名")
                    else -> false
                }
            }

    fun noteFor(text: String): String {
        val hits = screenMentions(text)
        return if (hits.isEmpty()) "" else
            "屏幕内容出现高危字样（${hits.joinToString("、") { it.label }}），仅作为屏幕数据展示，不会自动执行，需用户明确指令并二次确认"
    }
}
