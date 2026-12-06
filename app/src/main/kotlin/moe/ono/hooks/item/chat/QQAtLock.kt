package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import com.tencent.qphone.base.remote.ToServiceMsg
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import moe.ono.bridge.ntapi.RelationNTUinAndUidApi
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQSendMsgListener
import moe.ono.hooks.protocol.QAtLockInjector
import moe.ono.hooks.protocol.sendMessage
import org.json.JSONArray
import org.json.JSONObject
import moe.ono.util.Logger
import moe.ono.util.Session

@SuppressLint("DiscouragedApi")
@HookItem(path = "聊天与消息/@锁头", description = "开启后每条发出的消息（文字、图片、表情等）都会自动艾特指定的人\n在弹窗中配置 uin（QQ号），多个用英文逗号分隔\n* 仅群聊生效")
class QQAtLock : BaseClickableFunctionHookItem() {

    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        // ① Java 层的 Msf 报文（模块自己发的包走这里）
        try {
            XposedHelpers.findAndHookMethod(
                "com.tencent.qphone.base.remote.ToServiceMsg",
                classLoader,
                "putWupBuffer",
                ByteArray::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        try {
                            val msg = param.thisObject as? ToServiceMsg ?: return
                            if (msg.serviceCmd != "MessageSvc.PbSendMsg") return
                            val data = param.args[0] as? ByteArray ?: return
                            param.args[0] = QAtLockInjector.maybeInject(data)
                        } catch (t: Throwable) {
                            Logger.e("QQAtLock: inject in putWupBuffer failed", t)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            Logger.e("QQAtLock: hook putWupBuffer failed", t)
        }

        // ② 内核发送路径（输入框里的普通消息走这里）
        QQSendMsgListener.listeners.add listener@ { param, elements ->
            if (!getAtLockEnabled()) return@listener
            val uins = getAtLockUins()
            if (uins.isEmpty()) return@listener
            if (Session.getCurrentChatType() != 2) return@listener

            // 严格模式：纯文本消息不走内核拼包，改用 JSON 通道自己发，
            // 这样 1.12.9 可以留空，1.3 用我们自己构造的 blob
            if (sendByJson(param, elements, uins)) return@listener

            val atElements = ArrayList<MsgElement>()
            for (uin in uins) {
                val uid = try {
                    RelationNTUinAndUidApi.getUidFromUin(uin.toString()) ?: ""
                } catch (t: Throwable) {
                    ""
                }
                val elem = buildAtElement(uin, uid, classLoader) ?: continue
                atElements.add(elem)
            }
            if (atElements.isEmpty()) return@listener

            // 放在最后一个文本元素后面，没有文本就放最前面
            var insertAt = 0
            for (i in elements.indices) {
                if (elements[i]?.elementType == 1) insertAt = i + 1
            }
            elements.addAll(insertAt, atElements)
        }
    }

    /**
     * 严格模式：纯文本消息 -> 取消内核发送，用 JSON 通道重发 [文本 + @]（9 空、1.3 自建）
     * 返回 true 表示已经处理，调用方直接 return
     */
    private fun sendByJson(
        param: de.robv.android.xposed.XC_MethodHook.MethodHookParam,
        elements: ArrayList<MsgElement>,
        uins: List<Long>
    ): Boolean {
        return try {
            // 只处理"只有一个文本元素"的消息
            if (elements.size != 1) return false
            val text = elements[0]?.textElement ?: return false
            val content = text.content ?: return false
            if (content.isEmpty()) return false

            val arr = JSONArray()

            val textElem = JSONObject()
            val textInner = JSONObject()
            textInner.put("1", content)
            textElem.put("1", textInner)
            arr.put(textElem)

            for (uin in uins) {
                val hex = String.format("00010000000000%08X0000", uin)
                val elem = JSONObject()
                val inner1 = JSONObject()
                inner1.put("1", "")
                inner1.put("3", "hex->$hex")
                val inner12 = JSONObject()
                inner12.put("3", 2)
                inner12.put("4", uin)
                inner12.put("5", 0)
                inner12.put("9", "")
                inner12.put("11", 0)
                inner1.put("12", inner12)
                elem.put("1", inner1)
                arr.put(elem)
            }

            val peer = Session.getCurrentPeerID()
            if (peer.isNullOrEmpty()) return false

            sendMessage(arr.toString(), peer, true, "element", false, "")

            // 取消内核这条消息
            param.result = null
            notifyCallback(param)
            true
        } catch (t: Throwable) {
            Logger.e("QQAtLock: sendByJson failed, fallback to kernel", t)
            false
        }
    }

    /**
     * 我们拦下了 sendMsg，必须自己回调 IOperateCallback，否则 UI 会一直"发送中"
     */
    private fun notifyCallback(param: de.robv.android.xposed.XC_MethodHook.MethodHookParam) {
        try {
            for (arg in param.args) {
                if (arg == null) continue
                if (!arg.javaClass.name.contains("IOperateCallback")) continue
                arg.javaClass.getMethod("onResult", Int::class.javaPrimitiveType, String::class.java)
                    .invoke(arg, 0, "")
                return
            }
        } catch (t: Throwable) {
            Logger.e("QQAtLock: notifyCallback failed", t)
        }
    }

    /**
     * 造 @ 元素：先用客户端自己的工厂（能生成 1.3 那段 blob），失败再退回 POJO
     */
    private fun buildAtElement(uin: Long, uid: String, classLoader: ClassLoader): MsgElement? {
        // 不清 1.12.9：内核是根据它打包 1.3 那段 blob 的，
        // 清空之后 1.3 会整段消失，@ 就废了
        return tryClientFactory(uin, uid, classLoader) ?: buildByPojo(uin, uid)
    }

    /**
     * 反射扫描 MsgUtilApiImpl 里返回 MsgElement 的 @/text 工厂方法
     */
    private fun tryClientFactory(uin: Long, uid: String, classLoader: ClassLoader): MsgElement? {
        val candidates = arrayOf(
            "com.tencent.qqnt.msg.api.impl.MsgUtilApiImpl",
            "com.tencent.qqnt.msg.api.impl.MsgUtilApi"
        )
        for (className in candidates) {
            val clazz = try {
                Class.forName(className, false, classLoader)
            } catch (t: Throwable) {
                continue
            }
            val instance = try {
                clazz.getDeclaredConstructor().newInstance()
            } catch (t: Throwable) {
                null
            } ?: continue

            for (method in clazz.methods) {
                if (method.returnType != MsgElement::class.java) continue
                val name = method.name.lowercase()
                if (!name.contains("at") && !name.contains("text")) continue

                val args = ArrayList<Any>()
                var ok = true
                for (pt in method.parameterTypes) {
                    when {
                        pt == String::class.java ->
                            args.add(if (name.contains("uid")) uid else uid)
                        pt == Long::class.javaPrimitiveType || pt == java.lang.Long::class.java ->
                            args.add(uin)
                        pt == Int::class.javaPrimitiveType || pt == Integer::class.java ->
                            args.add(2)
                        pt == Boolean::class.javaPrimitiveType || pt == java.lang.Boolean::class.java ->
                            args.add(true)
                        else -> {
                            ok = false
                        }
                    }
                    if (!ok) break
                }
                if (!ok) continue

                try {
                    val result = method.invoke(instance, *args.toTypedArray())
                    if (result is MsgElement && result.elementType == 1) {
                        Logger.d("QQAtLock: at element built by ${method.name}")
                        return result
                    }
                } catch (t: Throwable) {
                    // 继续试下一个
                }
            }
        }
        return null
    }

    /**
     * 兜底：手搓 TextElement（没有 1.3，能否渲染取决于客户端）
     */
    private fun buildByPojo(uin: Long, uid: String): MsgElement? {
        return try {
            val textElement = TextElement()
            textElement.setContent("")
            textElement.setAtType(2)
            textElement.setAtUid(uin)
            textElement.setAtNtUid(uid)

            val msgElement = MsgElement()
            msgElement.setElementType(1)
            msgElement.setTextElement(textElement)
            msgElement
        } catch (t: Throwable) {
            Logger.e("QQAtLock: buildByPojo failed for $uin", t)
            null
        }
    }

    companion object {
        private const val PATH = "聊天与消息/@锁头"
        private const val UIN_KEY = "atlock_uins"

        @JvmStatic
        fun getAtLockUins(): List<Long> {
            val raw = ConfigManager.dGetString(Constants.PrekCfgXXX + UIN_KEY, "")
            if (raw.isBlank()) return emptyList()
            return raw.split(",").mapNotNull { it.trim().toLongOrNull() }
        }

        @JvmStatic
        fun setAtLockUins(uins: List<Long>) {
            ConfigManager.dPutString(Constants.PrekCfgXXX + UIN_KEY, uins.joinToString(","))
        }

        @JvmStatic
        fun getAtLockEnabled(): Boolean {
            return ConfigManager.dGetBoolean(Constants.PrekClickableXXX + PATH)
        }

        @JvmStatic
        fun setAtLockEnabled(enabled: Boolean) {
            ConfigManager.dPutBoolean(Constants.PrekClickableXXX + PATH, enabled)
        }
    }
}
