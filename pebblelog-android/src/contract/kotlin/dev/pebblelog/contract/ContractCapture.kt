package dev.pebblelog.contract

class CapturedRecord(
    val sequence: Long,
    val priority: Int,
    val source: Int,
    val flags: Int,
    val tag: ByteArray,
    val message: ByteArray
)

object ContractCapture {
    const val TRUNCATED = 1
    const val REPLACED = 2

    @JvmStatic external fun take(): CapturedRecord?
}
