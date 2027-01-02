package com.shadow.allthings.ui

import android.Manifest
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shadow.allthings.core.ShadowRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import androidx.fragment.app.FragmentActivity
import com.shadow.allthings.ui.theme.ShadowTheme
import com.shadow.allthings.vision.ScreenCaptureService

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    /** 批次 F3：构造注入运行时，不再静态读取全局单例。 */
    @Inject
    lateinit var appRuntime: ShadowRuntime

    companion object {
        /** 输入法把用户那句话带回主界面时使用。 */
        const val EXTRA_PREFILL = "shadow_prefill_text"
        /** 悬浮球唤起助手中枢时使用。 */
        const val EXTRA_OPEN_ASSISTANT = "shadow_open_assistant"
        /** 4.5.0 桌面小组件：点一下直达博士议会 / 语音对话。 */
        const val EXTRA_OPEN_COUNCIL = "shadow_widget_open_council"
        const val EXTRA_OPEN_VOICE = "shadow_widget_open_voice"

        /** v5.2.4：固定 16 位以内的 requestCode，绕开系统「lower 16 bits」校验。 */
        const val REQ_SCREEN_CAPTURE = 0x5053
        const val REQ_AUDIO = 0x5054
        /** 批量运行时权限：固定低位 1001，绝不动态递增（真机曾因超 16 位直接闪退）。 */
        const val REQ_BATCH = 1001
        const val REQ_BLE = 0x5056
        const val REQ_OVERLAY = 0x5057
        const val REQ_HOME_ROLE = 0x5058
        const val REQ_NOTIFICATION = 0x5059

        /**
         * 权限申请安全罩：固定低位编号 + try-catch。
         * 任何 ROM/系统抛 IllegalArgumentException（lower 16 bits）或 SecurityException，
         * 都不许闪退——直接平滑跳到本应用详情页让用户手动授权。
         */
        internal fun requestPermissionsSafely(
            activity: Activity,
            requestCode: Int,
            permissions: Array<String>
        ): Boolean {
            if (permissions.isEmpty()) return true
            return try {
                ActivityCompat.requestPermissions(activity, permissions, requestCode)
                true
            } catch (t: Throwable) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
                    activity.startActivity(
                        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(android.net.Uri.parse("package:${activity.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                false
            }
        }
    }

    private val vm: ShadowViewModel by viewModels()

    /**
     * v5.2.4：全部改回传统 startActivityForResult / requestPermissions。
     * 真机实测（5.2.3-anatomy）registerForActivityResult 在本机分配出的 requestCode 超出低 16 位，
     * 抛 IllegalArgumentException: Can only use lower 16 bits for requestCode@MainActivity.kt:259，
     * 直接导致「授权截屏并识别」点了没任何反应、视觉 10 项全红、蓝牙权限弹窗也弹不出来。
     * 固定 16 位以内的 requestCode 可以彻底绕开这条系统校验。
     */

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // onCreate 只做两件事：铺纯黑首帧 + 把装配推迟到首帧之后。
        // 这里绝不触碰数据库 / Keystore / Python / OpenCV / 语音引擎。
        setContent {
            // 批次 F3：Compose 层统一从 CompositionLocal 读取注入的运行时
            androidx.compose.runtime.CompositionLocalProvider(LocalShadowRuntime provides appRuntime) {
                ShadowTheme {
                    SafeBootWrapper(vm, this)
                }
            }
        }
        vm.requestScreenPermission = { requestScreenCapture() }
        vm.requestAudioPermission = { requestAudio() }
        vm.requestBlePermission = { requestBle() }
        vm.requestPermissionBatch = { perms ->
            if (perms.isNotEmpty()) {
                val ok = requestPermissionsSafely(this, REQ_BATCH, perms)
                if (!ok) vm.showVoiceHint("系统拒绝权限弹窗，已为你打开应用详情页，可手动授权。")
            }
        }
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") { requestNotificationPermission() }
        intent?.getStringExtra(EXTRA_PREFILL)?.takeIf { it.isNotBlank() }?.let { prefill ->
            vm.input = prefill
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_ASSISTANT, false) == true) vm.showAssistant()
        handleWidgetIntent(intent)
        if (isHomeIntent(intent)) vm.onHomeIntent()
        vm.requestOverlayPermission = { requestOverlayPermission() }
        vm.requestHomeRole = { requestHomeRole() }
    }

    /**
     * v5.2.1 全设备通用操控：外接键盘 / 游戏手柄 / 车机方向键左右切五页。
     * 输入框会先消费方向键做光标移动，所以不会打断打字。
     */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        val handled = com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            when (keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                android.view.KeyEvent.KEYCODE_BUTTON_R1,
                android.view.KeyEvent.KEYCODE_PAGE_DOWN -> {
                    stepPage(1)
                    true
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT,
                android.view.KeyEvent.KEYCODE_BUTTON_L1,
                android.view.KeyEvent.KEYCODE_PAGE_UP -> {
                    stepPage(-1)
                    true
                }
                else -> false
            }
        }.getOrDefault(false)
        return handled || super.onKeyDown(keyCode, event)
    }

    private fun stepPage(delta: Int) {
        val pages = Page.entries
        if (pages.isEmpty()) return
        val next = ((vm.page.ordinal + delta) % pages.size + pages.size) % pages.size
        vm.switchPage(pages[next])
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_PREFILL)?.takeIf { it.isNotBlank() }?.let { vm.input = it }
        if (intent.getBooleanExtra(EXTRA_OPEN_ASSISTANT, false)) vm.showAssistant()
        handleWidgetIntent(intent)
        if (isHomeIntent(intent)) vm.onHomeIntent()
    }

    private fun handleWidgetIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_COUNCIL, false) || intent.action == com.shadow.allthings.widget.LifeWidgetProvider.ACTION_OPEN_COUNCIL) {
            runCatching { vm.gotoPage("council", mapOf("node" to "能力清单")) }
        }
        if (intent.getBooleanExtra(EXTRA_OPEN_VOICE, false) || intent.action == com.shadow.allthings.widget.LifeWidgetProvider.ACTION_OPEN_VOICE) {
            runCatching {
                vm.switchPage(Page.SUBJECT)
                if (!vm.handsFreeOn) vm.toggleHandsFree()
            }
        }
    }

    private fun isHomeIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_MAIN && intent.categories?.contains(Intent.CATEGORY_HOME) == true

    private fun requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
                val rm = getSystemService(android.app.role.RoleManager::class.java)
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME) &&
                    !rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)
                ) {
                    @Suppress("DEPRECATION")
                    startActivityForResult(
                        rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME),
                        REQ_HOME_ROLE
                    )
                } else {
                    vm.openHomeSettings()
                }
            }.onFailure {
                vm.showVoiceHint("无法申请默认桌面：${it.message}")
                vm.openHomeSettings()
            }
        } else {
            vm.openHomeSettings()
        }
    }

    private fun requestOverlayPermission() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$packageName")
            ), REQ_OVERLAY)
        }.onFailure { vm.showVoiceHint("无法打开悬浮窗授权页：${it.message}") }
    }

    /**
     * 真 0 秒直进壳：第一帧直接渲染满血主界面，模块装配与首屏数据全部丢到后台。
     * 装配失败不闪退——由 RootScreen 顶部的 bootError 横幅展示原因。
     */
    @androidx.compose.runtime.Composable
    private fun SafeBootWrapper(vm: ShadowViewModel, activity: MainActivity) {
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") { appRuntime.init(activity.applicationContext) }
                appRuntime.ready
            }
            if (ready) {
                com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") { vm.onGraphReady() }
                    .onFailure { vm.reportBootError(it) }
            } else {
                vm.reportBootErrorText(
                    appRuntime.bootErrors.joinToString("\n")
                        .ifBlank { "核心存储未能初始化" }
                )
            }
        }
        RootScreen(vm, activity)
    }

    override fun onResume() {
        super.onResume()
        vm.onAppForeground(true)
        vm.onResume()
    }

    override fun onStop() {
        vm.onAppForeground(false)
        // 会话结束：一次性临时内容用完即焚
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") { if (appRuntime.ready) appRuntime.chats.clearSession() }
        // 第 27 卡：长视频解析索引只在内存，退后台即用完即焚
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") { com.shadow.allthings.vision.VideoTimelineAnalyzer.clear() }
        super.onStop()
    }

    private fun requestScreenCapture() {
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            val manager = getSystemService(MediaProjectionManager::class.java)
            @Suppress("DEPRECATION")
            startActivityForResult(manager.createScreenCaptureIntent(), REQ_SCREEN_CAPTURE)
        }.onFailure {
            vm.showVoiceHint("无法发起截屏授权：${it.message}")
        }
    }

    private fun requestAudio() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            requestPermissionsSafely(this, REQ_AUDIO, arrayOf(Manifest.permission.RECORD_AUDIO))
        }
    }

    /** Android 12+ 申请「附近的设备」；更低版本靠定位权限才能扫 BLE。 */
    private fun requestBle() {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            requestPermissionsSafely(this, REQ_BLE, missing.toTypedArray())
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        com.shadow.allthings.diagnostics.ErrorCenter.runCatching("MainActivity") {
            requestPermissionsSafely(this, REQ_NOTIFICATION, arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
    }

    /** 传统回调：截屏授权、悬浮窗、默认桌面角色三件事都在这里结算。 */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_SCREEN_CAPTURE -> {
                if (resultCode == Activity.RESULT_OK && data != null) {
                    val intent = Intent(this, ScreenCaptureService::class.java).apply {
                        putExtra(ScreenCaptureService.EXTRA_CODE, resultCode)
                        putExtra(ScreenCaptureService.EXTRA_DATA, data)
                    }
                    com.shadow.allthings.diagnostics.ErrorCenter
                        .runCatching("MainActivity") { ContextCompat.startForegroundService(this, intent) }
                        .onSuccess { vm.onVisionAuthorized() }
                        .onFailure { vm.onVisionDenied() }
                } else {
                    vm.onVisionDenied()
                }
            }
            REQ_OVERLAY -> {
                if (android.provider.Settings.canDrawOverlays(this)) vm.onOverlayGranted()
                else vm.showVoiceHint("没有「显示在其他应用上层」权限，悬浮球开不了")
            }
            REQ_HOME_ROLE -> vm.onHomeRoleResult(vm.isDefaultHome())
        }
    }

    /** 传统回调：麦克风 / 批量权限 / 蓝牙三条。 */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_AUDIO -> {
                if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                    vm.showVoiceHint("没有麦克风权限，语音输入用不了")
                }
            }
            REQ_BATCH -> {
                val denied = permissions.filterIndexed { index, _ ->
                    grantResults.getOrNull(index) != PackageManager.PERMISSION_GRANTED
                }
                vm.onPermissionBatchResult(denied)
            }
            REQ_BLE -> {
                val denied = permissions.filterIndexed { index, _ ->
                    grantResults.getOrNull(index) != PackageManager.PERMISSION_GRANTED
                }
                if (denied.isNotEmpty()) {
                    vm.showVoiceHint("蓝牙权限被拒绝：扫描/连接都用不了（${denied.first()}）")
                }
            }
        }
    }
}
