package com.shadow.feature.link

import com.shadow.allthings.link.HaEntity

/**
 * 批次 F4：连接页对外动作契约，由 app 侧 ViewModel 实现。
 * feature 只声明意图，不直接持有 ViewModel / 运行时 / 持久化实现。
 */
interface LinkActions {
    /** 对指定地址做真实探活并回读状态。 */
    fun probe(address: String)

    /** 发现局域网设备。 */
    fun scanLan()

    /** 重读设备库并刷新页面状态。 */
    fun onResume()

    /** 手动地址输入变更（页面不直接写状态）。 */
    fun onManualAddressChange(value: String)

    /** 按协议模板对目标主机发起真实握手探活。 */
    fun probeProtocol(protocolId: String, host: String, portText: String)

    /** 把命令模板示例填入调试台。 */
    fun fillDebugInput(example: String)

    /** 向对话/工具链下发一条自然语言指令（如「蓝牙扫描」）。 */
    fun sendText(text: String)

    /** 探测 Tailscale 通道可用性。 */
    fun refreshTailscale()

    /** 连接 rosbridge WebSocket。 */
    fun connectRos2(url: String)

    /** 断开 rosbridge。 */
    fun disconnectRos2()

    /** 通过 rosbridge 发布一条消息。 */
    fun publishRos2(topic: String, json: String)

    /** 通过 rosbridge 订阅主题。 */
    fun subscribeRos2(topic: String, type: String)

    /** 保存 Home Assistant 地址与令牌并建立连接。 */
    fun saveHa(url: String, token: String)

    /** mDNS 自动发现 Home Assistant。 */
    fun discoverHa()

    /** 断开 Home Assistant。 */
    fun disconnectHa()

    /** 切换 HA 实体开关状态（以真实回读为准）。 */
    fun toggleHa(entity: HaEntity)

    /** 执行 HA 场景 / 脚本。 */
    fun runHaScene(entity: HaEntity)
}
