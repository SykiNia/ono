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

            // 只在群聊生效 - 使用 Session 获取当前会话类型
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
                    Logger.e("QQAtLock", "getUidFromUin failed for $uin", e)
                }
            }

            // 构建 @ 元素数组
            val atElements = buildAtElements(uins, uinToNtUid)
            if (atElements.isEmpty()) return@listener

            // 插入到元素列表开头
            elements.addAll(0, atElements)
        }
    }

    private fun buildAtElements(uins: List<Long>, uinToNtUid: Map<Long, String>): ArrayList<com.tencent.qqnt.kernel.nativeinterface.MsgElement> {
        val result = ArrayList<com.tencent.qqnt.kernel.nativeinterface.MsgElement>()
        for (uin in uins) {
            val elem = createAtElement(uin, uinToNtUid[uin] ?: "")
            if (elem != null) result.add(elem)
        }
        return result
    }

    private fun createAtElement(uin: Long, ntUid: String): com.tencent.qqnt.kernel.nativeinterface.MsgElement? {
        return try {
            // 创建 TextElement 并设置 @ 相关字段
            val textElement = TextElement()
            textElement.setContent("")           // 内容为空
            textElement.setAtUid(uin)            // 设置 @ 的目标 UIN
            textElement.setAtType(2)             // 2 = @ 成员
            if (ntUid.isNotBlank()) {
                textElement.setAtNtUid(ntUid)    // 设置 NT UID (u_xxx 格式)
            }
            textElement.setAtType(2)             // 确保类型正确

            // 创建 MsgElement，elementType = 1 (文本)
            val msgElement = com.tencent.qqnt.kernel.nativeinterface.MsgElement()
            msgElement.setElementType(1)
            msgElement.setTextElement(textElement)
            msgElement
        } catch (e: Exception) {
            Logger.e("QQAtLock: ${e.message}", e)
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
