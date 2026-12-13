package com.esp32android.toolkit.core.bridge

/**
 * 嵌入式硬件转接网关配置。
 */
data class BridgeConfig(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
) {
    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 48321
    }
}

/**
 * 客户端访问权限分级。
 */
enum class BridgePermissionScope(val cliValue: String) {
    /** 仅允许查询状态与只读订阅串口/任务日志。 */
    MONITOR_ONLY("monitor-only"),

    /** 允许申请设备租约、刷写固件、擦除分区与写串口。 */
    FULL_CONTROL("full-control"),
}
