package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQSendMsgListener
import moe.ono.util.Logger
import moe.ono.util.Session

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

            // 构造 @ 元素
            val atElements = ArrayList<MsgElement>()
            for (uin in uins) {
                val elem = createAtElement(uin)
                if (elem != null) atElements.add(elem)
            }
            if (atElements.isEmpty()) return@listener

            // 插到最后一个文本元素后面；没有文本元素就放到最前面
            var insertAt = 0
            for (i in elements.indices) {
                val e = elements[i]
                if (e != null && e.elementType == 1) {
                    insertAt = i + 1
                }
            }
            elements.addAll(insertAt, atElements)
        }
    }

    /**
     * 构造一个 @ 元素：elementType=1，TextElement 内容为空、atType=2、atUid=uin、atNtUid 空
     * 对应包结构 {"1":{"1":"","3":"hex->0001...","12":{"3":2,"4":uin,"5":0,"9":"","11":0}}}
     */
    private fun createAtElement(uin: Long): MsgElement? {
        return try {
            val textElement = TextElement()
            textElement.setContent("")   // 1.1 空
            textElement.setAtType(2)     // 1.12.3 = 2（@ 成员）
            textElement.setAtUid(uin)    // 1.12.4 = uin
            textElement.setAtNtUid("")   // 1.12.9 空串

            val msgElement = MsgElement()
            msgElement.setElementType(1)
            msgElement.setTextElement(textElement)
            msgElement
        } catch (e: Exception) {
            Logger.e("QQAtLock: createAtElement failed for $uin", e)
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
