package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import android.text.TextUtils
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import de.robv.android.xposed.XC_MethodHook
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQSendMsgListener
import moe.ono.hooks._core.factory.HookItemFactory
import moe.ono.hooks.base.api.QQMsgRespHandler
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.Logger
import moe.ono.util.Session
import moe.ono.util.Utils
import moe.ono.bridge.ntapi.RelationNTUinAndUidApi
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("DiscouragedApi")
@HookItem(path = "聊天与消息/@锁头", description = "开启后每条发出的消息（文字、图片、表情等）都会自动艾特指定的人\n在弹窗中配置 uin（QQ号），多个用英文逗号分隔\n* 仅群聊生效")
class QQAtLock : BaseClickableFunctionHookItem() {

    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        QQSendMsgListener.listeners.add listener@ { param, elements ->
            if (!getAtLockEnabled()) return@listener

            val uins = getAtLockUins()
            if (uins.isEmpty()) return@listener

            // 只在群聊生效
            val chatType = Session.getCurrentChatType()
            if (chatType != 2) return@listener // 2 = GROUP

            // 预先解析所有 UIN 对应的 NT UID
            val uinToNtUid = mutableMapOf<Long, String>()
            for (uin in uins) {
                try {
                    val ntUid = RelationNTUinAndUidApi.getUidFromUin(uin.toString())
                    if (!ntUid.isNullOrBlank()) {
                        uinToNtUid[uin] = ntUid
                    }
                } catch (e: Exception) {
                    Logger.e("QQAtLock: getUidFromUin failed for $uin", e)
                }
            }

            // 直接构造 TextElement + MsgElement，模仿「艾特全体」的结构
            val atElements = ArrayList<com.tencent.qqnt.kernel.nativeinterface.MsgElement>()
            for (uin in getAtLockUins()) {
                val textElement = TextElement()
                textElement.setContent("")           // 1.1 = 空
                textElement.setAtUid(uin)            // 1.3 = atUid (uin)
                textElement.setAtType(2)             // 1.2 = 2 (@成员)
                // 1.5 (atNtUid) 留空，不设置

                val msgElement = com.tencent.qqnt.kernel.nativeinterface.MsgElement()
                msgElement.setElementType(1)  // 文本元素
                msgElement.setTextElement(textElement)
                atElements.add(msgElement)
            }

            if (atElements.isNotEmpty()) {
                elements.addAll(0, atElements)
            }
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
