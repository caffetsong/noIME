package com.kingzcheung.xime.speech

import java.io.ByteArrayOutputStream

/**
 * 豆包输入法在线语音（frontier-audio-ime-ws）协议的 protobuf 帧，手写编解码，零依赖。
 *
 * 请求 Request：2 token、3 service("ASR")、5 方法名、6 payload JSON、7 音频、8 request_id、9 frame_state
 * 响应 Response：1 request_id、2 task_id、3 service、4 message_type、5 status_code、7 ResultJSON
 */
object DoubaoImeProto {
    const val SERVICE = "ASR"
    const val METHOD_START_TASK = "StartTask"
    const val METHOD_START_SESSION = "StartSession"
    const val METHOD_TASK_REQUEST = "TaskRequest"
    const val METHOD_FINISH_SESSION = "FinishSession"
    const val FRAME_FIRST = 1
    const val FRAME_MIDDLE = 3
    const val FRAME_LAST = 9
    const val STATUS_OK = 20000000L

    data class Response(
        val requestId: String = "",
        val taskId: String = "",
        val service: String = "",
        val messageType: String = "",
        val statusCode: Long = 0L,
        val statusMessage: String = "",
        val resultJson: String = "",
    )

    fun encodeRequest(
        method: String,
        requestId: String,
        token: String = "",
        payload: String = "",
        audio: ByteArray? = null,
        frameState: Int = 0,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        if (token.isNotEmpty()) writeStr(out, 2, token)
        writeStr(out, 3, SERVICE)
        writeStr(out, 5, method)
        if (payload.isNotEmpty()) writeStr(out, 6, payload)
        if (audio != null) writeBytes(out, 7, audio)
        writeStr(out, 8, requestId)
        if (frameState != 0) writeVarintField(out, 9, frameState.toLong())
        return out.toByteArray()
    }

    fun decodeResponse(bytes: ByteArray): Response {
        var requestId = ""
        var taskId = ""
        var service = ""
        var messageType = ""
        var statusCode = 0L
        var statusMessage = ""
        var resultJson = ""
        var i = 0
        while (i < bytes.size) {
            val tag = readVarint(bytes, i) ?: break
            i = tag.second
            val field = (tag.first ushr 3).toInt()
            val wire = (tag.first and 7L).toInt()
            when (wire) {
                0 -> {
                    val v = readVarint(bytes, i) ?: break
                    i = v.second
                    if (field == 5) statusCode = v.first
                }
                2 -> {
                    val len = readVarint(bytes, i) ?: break
                    i = len.second
                    val n = len.first.toInt()
                    if (n < 0 || i + n > bytes.size) break
                    val value = bytes.copyOfRange(i, i + n)
                    i += n
                    when (field) {
                        1 -> requestId = String(value, Charsets.UTF_8)
                        2 -> taskId = String(value, Charsets.UTF_8)
                        3 -> service = String(value, Charsets.UTF_8)
                        4 -> messageType = String(value, Charsets.UTF_8)
                        6 -> statusMessage = String(value, Charsets.UTF_8)
                        7 -> resultJson = String(value, Charsets.UTF_8)
                    }
                }
                1 -> i += 8
                5 -> i += 4
                else -> break
            }
        }
        return Response(requestId, taskId, service, messageType, statusCode, statusMessage, resultJson)
    }

    private fun writeStr(out: ByteArrayOutputStream, field: Int, value: String) =
        writeBytes(out, field, value.toByteArray(Charsets.UTF_8))

    private fun writeBytes(out: ByteArrayOutputStream, field: Int, value: ByteArray) {
        writeVarint(out, ((field.toLong() shl 3) or 2L))
        writeVarint(out, value.size.toLong())
        out.write(value)
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, ((field.toLong() shl 3) or 0L))
        writeVarint(out, value)
    }

    private fun writeVarint(out: ByteArrayOutputStream, v0: Long) {
        var v = v0
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7F).toInt())
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        var i = start
        var shift = 0
        var result = 0L
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            i++
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result to i
            shift += 7
            if (shift > 63) return null
        }
        return null
    }
}
