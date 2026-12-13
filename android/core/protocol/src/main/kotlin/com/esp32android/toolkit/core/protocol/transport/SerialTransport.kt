package com.esp32android.toolkit.core.protocol.transport

/**
 * 串口传输抽象接口（SerialTransport）。
 * `:core:protocol` 通过此接口与具体 USB/模拟链路解耦，以支持纯 JVM 单元测试。
 */
interface SerialTransport {
    /** 链路当前是否已打开。 */
    val isOpen: Boolean

    /**
     * 从串口读取数据到 [buffer] 或返回读取到的字节数组。
     * @param maxBytes 期望读取的最大字节数
     * @param timeoutMs 超时时间（毫秒）
     */
    suspend fun read(maxBytes: Int, timeoutMs: Int): ByteArray

    /**
     * 向串口写入数据。
     * @param data 待写入的原始字节数据
     * @param timeoutMs 超时时间（毫秒）
     */
    suspend fun write(data: ByteArray, timeoutMs: Int)

    /** 切换传输波特率（Baud Rate）。 */
    suspend fun setBaudRate(baudRate: Int)

    /** 控制 DTR（Data Terminal Ready，数据终端就绪）电平。 */
    suspend fun setDtr(enabled: Boolean)

    /** 控制 RTS（Request To Send，请求发送）电平。 */
    suspend fun setRts(enabled: Boolean)

    /** 清空接收/发送缓冲区。 */
    suspend fun purgeBuffers(purgeRx: Boolean = true, purgeTx: Boolean = true)
}
