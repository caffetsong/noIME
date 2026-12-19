package com.kingzcheung.xime.clipboard.sync.wetype

import java.io.ByteArrayOutputStream

/** 微信输入法协议解析/编码错误。 */
internal class WxProtoException(message: String) : Exception(message)

internal class ProtoWriter {
    private val out = ByteArrayOutputStream(64)
    fun varint(field: Int, value: Long) { tag(field, 0); writeVarint(value) }
    fun bool(field: Int, value: Boolean) = varint(field, if (value) 1 else 0)
    fun bytes(field: Int, value: ByteArray) {
        tag(field, 2)
        writeVarint(value.size.toLong())
        out.write(value)
    }
    fun str(field: Int, value: String) = bytes(field, value.toByteArray(Charsets.UTF_8))
    private fun tag(field: Int, wire: Int) = writeVarint((field.toLong() shl 3) or wire.toLong())
    private fun writeVarint(v0: Long) {
        var v = v0
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7F).toInt())
    }
    fun toByteArray(): ByteArray = out.toByteArray()
}

internal inline fun protoMessage(block: ProtoWriter.() -> Unit): ByteArray =
    ProtoWriter().apply(block).toByteArray()

internal class ProtoReader(private val data: ByteArray) {
    private var pos = 0
    class Field(val num: Int, val wire: Int, val varint: Long, val bytes: ByteArray?)
    fun next(): Field? {
        if (pos >= data.size) return null
        val tag = readVarint()
        val num = (tag ushr 3).toInt()
        val wire = (tag and 7L).toInt()
        return when (wire) {
            0 -> Field(num, wire, readVarint(), null)
            1 -> {
                if (pos + 8 > data.size) throw WxProtoException("字段 $num 截断")
                pos += 8
                Field(num, wire, 0L, null)
            }
            5 -> {
                if (pos + 4 > data.size) throw WxProtoException("字段 $num 截断")
                pos += 4
                Field(num, wire, 0L, null)
            }
            2 -> {
                val len = readVarint()
                if (len < 0 || len > data.size - pos) throw WxProtoException("字段 $num 长度越界")
                val end = pos + len.toInt()
                val b = data.copyOfRange(pos, end)
                pos = end
                Field(num, wire, 0L, b)
            }
            else -> throw WxProtoException("不支持的 wire type $wire")
        }
    }
    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (pos >= data.size) throw WxProtoException("varint 截断")
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) throw WxProtoException("varint 过长")
        }
    }
}

private fun ProtoReader.Field.asBytes(): ByteArray {
    if (wire != 2 || bytes == null) throw WxProtoException("字段 $num 不是 bytes")
    return bytes
}

private fun ProtoReader.Field.asString(): String {
    if (wire != 2 || bytes == null) throw WxProtoException("字段 $num 不是字符串")
    return String(bytes, Charsets.UTF_8)
}

private fun ProtoReader.Field.asLong(): Long {
    if (wire != 0) throw WxProtoException("字段 $num 不是 varint")
    return varint
}

internal data class WxDevice(val name: String, val platform: Int)

internal data class WxGroupDevice(val name: String, val platform: Int, val supportFileTransfer: Boolean)

internal data class WxBoundDevice(val uin: Long, val device: WxGroupDevice)

internal data class WxClipboardMsg(
    val version: Long,
    val type: Int,
    val expireAt: Long,
    val binaryData: ByteArray?,
    val fromUin: Long,
    val traceId: String,
)

internal data class WxGroup(val id: Long, val devices: List<WxBoundDevice>, val clipboard: WxClipboardMsg?)

/** 微信输入法业务消息的 protobuf 编解码（字段号来自 wx-ime-sdk 的 wetype.proto）。 */
internal object WxMsg {
    data class EcdhResponse(val status: Int, val publicKey: String, val keyExpiry: Long, val genUinToken: String)
    data class UinResponse(val status: Int, val uin: Long)
    data class BindResponse(val status: Int, val bindId: String, val state: Int, val device: WxDevice?)
    data class FetchBindResponse(val status: Int, val state: Int)
    data class GroupResponse(val status: Int?, val group: WxGroup?)
    data class SendClipboardResponse(val status: Int, val version: Long)
    data class CosResponse(val uploadUrl: String, val downloadUrl: String, val sizeLimitKib: Long)
    data class BaseResponse(val field2: Int?, val body: ByteArray?)

    fun timestampMs(body: ByteArray): Long {
        var ms = 0L
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            if (f.num == 1) ms = f.asLong()
        }
        if (ms <= 0) throw WxProtoException("服务端时间戳无效")
        return ms
    }

    fun ecdhRequest(
        publicKey: String,
        previousServerKey: String,
        needUin: Boolean,
        deviceCode: String,
        uin: Long,
        uinToken: String?,
        deviceToken: String,
        deviceInfo: String,
        deviceName: String,
    ): ByteArray = protoMessage {
        str(1, publicKey)
        str(2, previousServerKey)
        if (needUin) bool(3, true)
        str(4, deviceCode)
        if (uin != 0L) varint(5, uin)
        if (uinToken != null) str(6, uinToken)
        str(7, deviceToken)
        str(8, deviceInfo)
        str(9, deviceName)
    }

    fun uinRequest(deviceCode: String, serverKey: String, uuid: String, deviceToken: String): ByteArray = protoMessage {
        str(1, deviceCode)
        str(2, serverKey)
        str(4, uuid)
        str(5, deviceToken)
    }

    fun ecdhResponse(body: ByteArray): EcdhResponse {
        var status: Int? = null
        var pub = ""
        var expiry = 0L
        var token = ""
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> status = f.asLong().toInt()
                2 -> pub = f.asString()
                3 -> expiry = f.asLong()
                4 -> token = f.asString()
            }
        }
        if (status == null) throw WxProtoException("握手响应缺 status")
        return EcdhResponse(status, pub, expiry, token)
    }

    fun uinResponse(body: ByteArray): UinResponse {
        var status: Int? = null
        var uin = 0L
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> status = f.asLong().toInt()
                2 -> uin = f.asLong()
            }
        }
        if (status == null) throw WxProtoException("注册响应缺 status")
        return UinResponse(status, uin)
    }

    fun device(name: String, platform: Int): ByteArray = protoMessage {
        str(1, name)
        varint(2, platform.toLong())
    }

    fun bindRequest(uin: Long, platform: Int, code: String, deviceName: String): ByteArray = protoMessage {
        varint(1, uin)
        varint(2, platform.toLong())
        str(3, code)
        bytes(5, device(deviceName, platform))
    }

    fun bindResponse(body: ByteArray): BindResponse {
        var status: Int? = null
        var bindId = ""
        var state = 0
        var device: WxDevice? = null
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> status = f.asLong().toInt()
                2 -> bindId = f.asString()
                3 -> state = f.asLong().toInt()
                4 -> device = decodeDevice(f.asBytes())
            }
        }
        if (status == null) throw WxProtoException("绑定响应缺 status")
        return BindResponse(status, bindId, state, device)
    }

    fun fetchBindRequest(uin: Long, platform: Int, bindId: String): ByteArray = protoMessage {
        varint(1, uin)
        varint(2, platform.toLong())
        str(3, bindId)
    }

    fun fetchBindResponse(body: ByteArray): FetchBindResponse {
        var status: Int? = null
        var state: Int? = null
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> status = f.asLong().toInt()
                2 -> state = f.asLong().toInt()
            }
        }
        if (status == null) throw WxProtoException("绑定查询响应缺 status")
        if (state == null) throw WxProtoException("绑定查询响应缺 state")
        return FetchBindResponse(status, state)
    }

    fun groupRequest(uin: Long, platform: Int, filter: Int, clipboardVersion: Long?): ByteArray = protoMessage {
        varint(1, uin)
        varint(2, platform.toLong())
        varint(3, filter.toLong())
        if (clipboardVersion != null) varint(4, clipboardVersion)
    }

    fun groupResponse(body: ByteArray): GroupResponse {
        var status: Int? = null
        var group: WxGroup? = null
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> group = group(f.asBytes())
                2 -> status = f.asLong().toInt()
            }
        }
        return GroupResponse(status, group)
    }

    fun group(body: ByteArray): WxGroup {
        var id = 0L
        val devices = ArrayList<WxBoundDevice>()
        var clipboard: WxClipboardMsg? = null
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> id = f.asLong()
                2 -> devices += boundDevice(f.asBytes())
                3 -> clipboard = clipboardMsg(f.asBytes())
            }
        }
        return WxGroup(id, devices, clipboard)
    }

    private fun decodeDevice(bytes: ByteArray): WxDevice {
        var name: String? = null
        var platform: Int? = null
        val r = ProtoReader(bytes)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> name = f.asString()
                2 -> platform = f.asLong().toInt()
            }
        }
        if (name == null || platform == null) throw WxProtoException("设备信息缺字段")
        return WxDevice(name, platform)
    }

    private fun boundDevice(bytes: ByteArray): WxBoundDevice {
        var uin = 0L
        var device: WxGroupDevice? = null
        val r = ProtoReader(bytes)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> uin = f.asLong()
                2 -> device = groupDevice(f.asBytes())
            }
        }
        if (uin == 0L) throw WxProtoException("组成员缺 uin")
        val d = device ?: throw WxProtoException("组成员缺设备信息")
        return WxBoundDevice(uin, d)
    }

    private fun groupDevice(bytes: ByteArray): WxGroupDevice {
        var name: String? = null
        var platform: Int? = null
        var fileTransfer = false
        val r = ProtoReader(bytes)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> name = f.asString()
                2 -> platform = f.asLong().toInt()
                5 -> fileTransfer = f.asLong() != 0L
            }
        }
        if (name == null || platform == null) throw WxProtoException("组成员设备缺字段")
        return WxGroupDevice(name, platform, fileTransfer)
    }

    private fun clipboardMsg(bytes: ByteArray): WxClipboardMsg {
        var ver = 0L
        var type = 0
        var expireAt = 0L
        var data: ByteArray? = null
        var fromUin = 0L
        var trace = ""
        val r = ProtoReader(bytes)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> ver = f.asLong()
                2 -> type = f.asLong().toInt()
                4 -> expireAt = f.asLong()
                6 -> data = f.asBytes()
                7 -> fromUin = f.asLong()
                9 -> trace = f.asString()
            }
        }
        return WxClipboardMsg(ver, type, expireAt, data, fromUin, trace)
    }

    fun sendClipboardRequest(
        uin: Long,
        platform: Int,
        groupId: Long,
        type: Int,
        binaryData: ByteArray,
        traceId: String,
    ): ByteArray = protoMessage {
        val msg = protoMessage {
            varint(2, type.toLong())
            bytes(6, binaryData)
            str(9, traceId)
        }
        varint(1, uin)
        varint(2, platform.toLong())
        bytes(3, msg)
        varint(4, groupId)
    }

    fun sendClipboardResponse(body: ByteArray): SendClipboardResponse {
        var status: Int? = null
        var version = 0L
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                1 -> status = f.asLong().toInt()
                2 -> version = f.asLong()
            }
        }
        if (status == null) throw WxProtoException("发送响应缺 status")
        return SendClipboardResponse(status, version)
    }

    fun cosRequest(timestampMs: Long): ByteArray {
        val ext = "{\"log_fully_custom_path\":\"$timestampMs\"}"
        return protoMessage {
            varint(1, 6)
            str(2, ext)
            varint(3, 3)
        }
    }

    fun cosResponse(body: ByteArray): CosResponse {
        var upload = ""
        var download = ""
        var limit = 0L
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                4 -> download = f.asString()
                5 -> upload = f.asString()
                6 -> limit = f.asLong()
            }
        }
        return CosResponse(upload, download, limit)
    }

    fun baseResponse(body: ByteArray): BaseResponse {
        var field2: Int? = null
        var inner: ByteArray? = null
        val r = ProtoReader(body)
        while (true) {
            val f = r.next() ?: break
            when (f.num) {
                2 -> field2 = f.asLong().toInt()
                6 -> inner = f.asBytes()
            }
        }
        return BaseResponse(field2, inner)
    }

    fun envelope(uin: Long, command: Int, deviceInfo: String, stamp: Long, body: ByteArray): ByteArray = protoMessage {
        val header = protoMessage {
            fun item(k: String, v: String) {
                bytes(1, protoMessage { str(1, k); str(2, v) })
            }
            item("vid", uin.toString())
            item("app_ver", WxWire.VERSION)
            item("platform", "1")
            item("device", deviceInfo)
            item("channelid", "")
            item("client_timestamp", stamp.toString())
        }
        varint(2, uin)
        varint(3, command.toLong())
        bytes(4, header)
        bytes(5, body)
    }
}
