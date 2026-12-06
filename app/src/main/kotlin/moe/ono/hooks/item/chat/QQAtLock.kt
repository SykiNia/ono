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
        QQSendMsgListener.listeners.add listener@ { _, elements ->
            if (!getAtLockEnabled()) return@listener
            val uins = getAtLockUins()
            if (uins.isEmpty()) return@listener
            if (Session.getCurrentChatType() != 2) return@listener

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
     * 造 @ 元素：先用客户端自己的工厂（能生成 1.3 那段 blob），失败再退回 POJO
     */
    private fun buildAtElement(uin: Long, uid: String, classLoader: ClassLoader): MsgElement? {
        val elem = tryClientFactory(uin, uid, classLoader) ?: buildByPojo(uin, uid)
        return elem?.also { clearAtNtUid(it) }
    }

    /**
     * 把 1.12.9（atNtUid）置空
     */
    private fun clearAtNtUid(elem: MsgElement) {
        try {
            elem.textElement?.setAtNtUid("")
        } catch (t: Throwable) {
            Logger.e("QQAtLock: clearAtNtUid failed", t)
        }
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
