package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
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
import moe.ono.util.Logger
import moe.ono.util.Session
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Method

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

            // 严格模式：纯文本消息不走内核拼包，改用 JSON 通道自己发
            // 这样 1.12.9 可以留空，1.3 用我们自己构造的 blob
            if (sendByJson(param, elements, uins)) return@listener

            // 其它消息（图片/表情等）：往元素列表里塞 @ 元素
            val atElements = ArrayList<MsgElement>()
            for (uin in uins) {
                val elem = buildAtElement(uin, classLoader) ?: continue
                atElements.add(elem)
            }
            if (atElements.isEmpty()) return@listener

            var insertAt = 0
            for (i in elements.indices) {
                if (elements[i]?.elementType == 1) insertAt = i + 1
            }
            elements.addAll(insertAt, atElements)
        }
    }

    /**
     * 严格模式：纯文本消息 -> 取消内核发送，用 JSON 通道重发 [文本 + @]（9 空、1.3 自建）
     */
    private fun sendByJson(
        param: XC_MethodHook.MethodHookParam,
        elements: ArrayList<MsgElement>,
        uins: List<Long>
    ): Boolean {
        return try {
            if (elements.size != 1) return false
            val text = elements[0]?.textElement ?: return false
            val content = text.content ?: return false
            if (content.isEmpty()) return false

            val arr = JSONArray()

            val textElem = JSONObject()
            textElem.put("1", JSONObject().apply { put("1", content) })
            arr.put(textElem)

            for (uin in uins) {
                arr.put(buildAtElementJson(uin))
            }

            val peer = Session.getCurrentPeerID()
            if (peer.isNullOrEmpty()) return false

            // 关键：自己发包时关掉字节注入，否则会被追加第二个 @
            QAtLockInjector.withoutInject {
                sendMessage(arr.toString(), peer, true, "element", false, "")
            }

            param.result = null
            notifyCallback(param)
            true
        } catch (t: Throwable) {
            Logger.e("QQAtLock: sendByJson failed, fallback to kernel", t)
            false
        }
    }

    private fun buildAtElementJson(uin: Long): JSONObject {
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
        return elem
    }

    /**
     * 我们拦下了 sendMsg，必须自己回调 IOperateCallback，否则 UI 会一直"发送中"
     */
    private fun notifyCallback(param: XC_MethodHook.MethodHookParam) {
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
     * 造 @ 元素：优先用客户端工厂（它能生成 1.3），失败退回 POJO
     */
    private fun buildAtElement(uin: Long, classLoader: ClassLoader): MsgElement? {
        val uid = getUid(uin)
        val factory = resolveFactory(classLoader)
        if (factory != null) {
            val (instance, method) = factory
            try {
                val args = method.parameterTypes.map { pt ->
                    when {
                        pt == String::class.java -> uid
                        pt == Long::class.javaPrimitiveType || pt == java.lang.Long::class.java -> uin
                        pt == Int::class.javaPrimitiveType || pt == Integer::class.java -> 2
                        pt == Boolean::class.javaPrimitiveType || pt == java.lang.Boolean::class.java -> true
                        else -> throw IllegalStateException("unsupported param $pt")
                    }
                }.toTypedArray()
                val result = method.invoke(instance, *args)
                if (result is MsgElement && result.elementType == 1) return result
            } catch (t: Throwable) {
                // 落到 POJO
            }
        }
        return buildByPojo(uin, uid)
    }

    private fun buildByPojo(uin: Long, uid: String): MsgElement? {
        return try {
            val textElement = com.tencent.qqnt.kernel.nativeinterface.TextElement()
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

        // 工厂只解析一次，避免每条消息都反射扫一遍
        @Volatile
        private var factoryResolved = false
        @Volatile
        private var factoryInstance: Any? = null
        @Volatile
        private var factoryMethod: Method? = null

        private val uidCache = HashMap<Long, String>()

        @Volatile
        private var factoryLock = Any()

        private fun resolveFactory(classLoader: ClassLoader): Pair<Any, Method>? {
            if (factoryResolved) {
                val i = factoryInstance
                val m = factoryMethod
                return if (i != null && m != null) i to m else null
            }
            synchronized(factoryLock) {
                if (factoryResolved) {
                    val i = factoryInstance
                    val m = factoryMethod
                    return if (i != null && m != null) i to m else null
                }
                factoryResolved = true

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

                        var ok = true
                        for (pt in method.parameterTypes) {
                            if (pt != String::class.java &&
                                pt != Long::class.javaPrimitiveType &&
                                pt != java.lang.Long::class.java &&
                                pt != Int::class.javaPrimitiveType &&
                                pt != Integer::class.java &&
                                pt != Boolean::class.javaPrimitiveType &&
                                pt != java.lang.Boolean::class.java
                            ) {
                                ok = false
                                break
                            }
                        }
                        if (!ok) continue

                        factoryInstance = instance
                        factoryMethod = method
                        Logger.d("QQAtLock: at factory = ${className}#${method.name}")
                        return instance to method
                    }
                }
            }
            return null
        }

        private fun getUid(uin: Long): String {
            synchronized(uidCache) {
                uidCache[uin]?.let { return it }
            }
            val uid = try {
                RelationNTUinAndUidApi.getUidFromUin(uin.toString()) ?: ""
            } catch (t: Throwable) {
                ""
            }
            synchronized(uidCache) {
                if (uid.isNotEmpty()) uidCache[uin] = uid
            }
            return uid
        }

        // 配置全内存缓存：热路径（每次发包）不再读 SharedPreferences
        @Volatile
        private var cfgLoaded = false

        @Volatile
        private var cfgEnabled = false

        @Volatile
        private var cfgUins: List<Long> = emptyList()

        private fun ensureCfg() {
            if (cfgLoaded) return
            synchronized(uidCache) {
                if (cfgLoaded) return
                cfgEnabled = ConfigManager.dGetBoolean(Constants.PrekClickableXXX + PATH)
                val raw = ConfigManager.dGetString(Constants.PrekCfgXXX + UIN_KEY, "")
                cfgUins = if (raw.isBlank()) emptyList()
                else raw.split(",").mapNotNull { it.trim().toLongOrNull() }
                cfgLoaded = true
            }
        }

        @JvmStatic
        fun getAtLockUins(): List<Long> {
            ensureCfg()
            return cfgUins
        }

        @JvmStatic
        fun setAtLockUins(uins: List<Long>) {
            ConfigManager.dPutString(Constants.PrekCfgXXX + UIN_KEY, uins.joinToString(","))
            cfgUins = uins
            cfgLoaded = true
            synchronized(uidCache) { uidCache.clear() }
        }

        @JvmStatic
        fun getAtLockEnabled(): Boolean {
            ensureCfg()
            return cfgEnabled
        }

        @JvmStatic
        fun setAtLockEnabled(enabled: Boolean) {
            ConfigManager.dPutBoolean(Constants.PrekClickableXXX + PATH, enabled)
            cfgEnabled = enabled
            cfgLoaded = true
        }
    }
}
