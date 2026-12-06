package moe.ono.hooks.protocol

import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import moe.ono.hooks.item.chat.QQAtLock
import moe.ono.util.Logger
import moe.ono.util.Session
import java.io.ByteArrayOutputStream

/**
 * @锁头：在 MessageSvc.PbSendMsg 的字节层把 @ 元素追加到 3.1.2，
 * 这样 1.3（hex-> blob）由 JSON 侧生成，且仍然是同一条消息。
 */
object QAtLockInjector {

    /** 自己在发 JSON 包时置位，避免被本注入器二次追加 @ */
    private val skip = ThreadLocal<Boolean>()

    /**
     * 在块内关闭注入（给 sendMessage 用）
     */
    fun withoutInject(block: () -> Unit) {
        skip.set(true)
        try {
            block()
        } finally {
            skip.remove()
        }
    }

    /**
     * 入口：如果不是群聊 / 没开 / 没配 uin，原样返回
     */
    fun maybeInject(packet: ByteArray): ByteArray {
        return try {
            if (skip.get() == true) return packet
            if (!QQAtLock.getAtLockEnabled()) return packet
            val uins = QQAtLock.getAtLockUins()
            if (uins.isEmpty()) return packet
            // 只在群聊生效
            if (Session.getCurrentChatType() != 2) return packet

            val elementBytes = cachedElementBytes(uins)
            if (elementBytes.isEmpty()) return packet

            injectIntoPacket(packet, elementBytes)
        } catch (t: Throwable) {
            Logger.e("QAtLockInjector: inject failed", t)
            packet
        }
    }

    @Volatile
    private var cachedUins: List<Long> = emptyList()

    @Volatile
    private var cachedElems: List<ByteArray> = emptyList()

    /**
     * 元素字节只编码一次，uin 列表变了才重算
     */
    private fun cachedElementBytes(uins: List<Long>): List<ByteArray> {
        if (uins == cachedUins) return cachedElems
        val list = ArrayList<ByteArray>()
        for (uin in uins) {
            try {
                val bytes = buildMessage(buildAtElementJson(uin))
                if (bytes.isNotEmpty()) list.add(bytes)
            } catch (e: Exception) {
                Logger.e("QAtLockInjector: buildMessage failed for $uin", e)
            }
        }
        cachedElems = list
        cachedUins = uins
        return list
    }

    /**
     * 和「艾特全体」一致的 @ 元素 JSON：
     * {"1":{"1":"","3":"hex->0001 0000 0000 00 <uin> 0000","12":{"3":2,"4":uin,"5":0,"9":"","11":0}}}
     */
    private fun buildAtElementJson(uin: Long): String {
        val hex = String.format("00010000000000%08X0000", uin)
        return "{\"1\":{\"1\":\"\",\"3\":\"hex->" + hex + "\"," +
                "\"12\":{\"3\":2,\"4\":" + uin + ",\"5\":0,\"9\":\"\",\"11\":0}}}"
    }

    /**
     * 把元素字节追加到 PbSendMsg 的 3.1.2
     *   3 (msgBody) { 1 (info) { 2 repeated elements } }
     */
    private fun injectIntoPacket(packet: ByteArray, elements: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val dst = CodedOutputStream.newInstance(out)
        val src = CodedInputStream.newInstance(packet)

        while (true) {
            val tag = src.readTag()
            if (tag == 0) break
            val field = tag ushr 3
            val wire = tag and 7

            if (field == 3 && wire == 2) {
                val body = src.readByteArray()
                dst.writeByteArray(3, injectIntoBody(body, elements))
            } else {
                copyOne(src, dst, field, wire)
            }
        }

        dst.flush()
        return out.toByteArray()
    }

    /** msgBody: 找到字段 1（info），在它里面追加 2 */
    private fun injectIntoBody(body: ByteArray, elements: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val dst = CodedOutputStream.newInstance(out)
        val src = CodedInputStream.newInstance(body)
        var patched = false

        while (true) {
            val tag = src.readTag()
            if (tag == 0) break
            val field = tag ushr 3
            val wire = tag and 7

            if (field == 1 && wire == 2) {
                val info = src.readByteArray()
                dst.writeByteArray(1, appendElements(info, elements))
                patched = true
            } else {
                copyOne(src, dst, field, wire)
            }
        }

        if (!patched) {
            // 没有 info 字段，自己补一个 1{ 2: elements }
            for (e in elements) dst.writeByteArray(2, e)
        }

        dst.flush()
        return out.toByteArray()
    }

    /** info 里所有字段原样拷贝，最后追加 2（repeated element） */
    private fun appendElements(info: ByteArray, elements: List<ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        val dst = CodedOutputStream.newInstance(out)
        val src = CodedInputStream.newInstance(info)

        while (true) {
            val tag = src.readTag()
            if (tag == 0) break
            val field = tag ushr 3
            val wire = tag and 7
            copyOne(src, dst, field, wire)
        }

        for (e in elements) {
            dst.writeByteArray(2, e)
        }

        dst.flush()
        return out.toByteArray()
    }

    /** 按 wire type 原样搬运一个字段 */
    private fun copyOne(src: CodedInputStream, dst: CodedOutputStream, field: Int, wire: Int) {
        when (wire) {
            0 -> dst.writeInt64(field, src.readInt64())
            1 -> dst.writeFixed64(field, src.readFixed64())
            2 -> dst.writeByteArray(field, src.readByteArray())
            5 -> dst.writeFixed32(field, src.readFixed32())
            else -> throw IllegalStateException("unsupported wire type: $wire")
        }
    }
}
