package com.esp32android.toolkit.core.protocol.engine

import kotlinx.serialization.Serializable

/**
 * 刷写引擎核心状态机阶段（对应规格书第 5.2 节）。
 */
enum class FlasherPhase {
    IDLE,
    CONNECTING,
    RESETTING_TO_BOOTLOADER,
    WAITING_REENUMERATION,
    SYNCING,
    DETECTING_CHIP,
    UPLOADING_STUB,
    CHANGING_BAUDRATE,
    ATTACHING_FLASH,
    ERASING,
    FLASHING,
    VERIFYING_MD5,
    HARD_RESET,
    SUCCESS,
    CANCELLED,
    ERROR,
}

@Serializable
enum class FlashMode(val cliValue: String) {
    KEEP("keep"),
    QIO("qio"),
    QOUT("qout"),
    DIO("dio"),
    DOUT("dout"),
}

@Serializable
enum class FlashFreq(val cliValue: String) {
    KEEP("keep"),
    FREQ_80M("80m"),
    FREQ_40M("40m"),
    FREQ_26M("26m"),
    FREQ_20M("20m"),
}

@Serializable
enum class BeforeResetMode(val cliValue: String) {
    DEFAULT_RESET("default_reset"),
    USB_RESET("usb_reset"),
    NO_RESET("no_reset"),
}

@Serializable
enum class AfterResetMode(val cliValue: String) {
    HARD_RESET("hard_reset"),
    NO_RESET("no_reset"),
    NO_RESET_STUB("no_reset_stub"),
}

/**
 * 全量 `esptool` 兼容烧录参数配置。
 */
@Serializable
data class FlashOptions(
    val baudRate: Int = 921600,
    val flashMode: FlashMode = FlashMode.KEEP,
    val flashFreq: FlashFreq = FlashFreq.KEEP,
    val flashSize: String = "detect",
    val beforeReset: BeforeResetMode = BeforeResetMode.DEFAULT_RESET,
    val afterReset: AfterResetMode = AfterResetMode.HARD_RESET,
    val useStub: Boolean = true,
    val compress: Boolean = true,
    val verifyMd5: Boolean = true,
    val eraseAll: Boolean = false,
)

/**
 * 实时刷写进度快照。
 */
@Serializable
data class FlashProgress(
    val phase: FlasherPhase = FlasherPhase.IDLE,
    val progressPercent: Float = 0f,
    val currentRegionIndex: Int = 0,
    val totalRegions: Int = 0,
    val speedKBps: Float = 0f,
    val etaSeconds: Int? = null,
    val message: String = "",
)
