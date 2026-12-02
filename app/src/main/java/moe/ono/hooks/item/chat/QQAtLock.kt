package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import android.text.TextUtils
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
import com.tencent.qqnt.kernel.nativeinterface.TextElement
import de.robv.android.xposed.XC_MethodHook
import moe.ono.config.CacheConfig
import moe.ono.config.ONOConf
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQSendMsgListener
import moe.ono.hooks._core.factory.HookItemFactory
import moe.ono.hooks.base.api.QQMsgRespHandler
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.Logger
import moe.ono.util.Utils
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

@SuppressLint("DiscouragedApi")
@HookItem(path = "聊天与消息/@锁头", description = "开启后每条发出的消息（文字、图片、表情等）都会自动艾特指定的人\n在弹窗中配置 uin（QQ号），多个用英文逗号分隔\n* 仅群聊生效")
class QQAtLock : BaseClickableFunctionHookItem() {

    private val listenerHandle = AtomicInteger(0)

    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        val handle = listenerHandle.incrementAndGet()
        QQSendMsgListener.listeners.add { param, elements ->
            if (!isEnabled()) return@listeners

            val uins = getAtLockUins()
            if (uins.isEmpty()) return@listeners

            // 只在群聊生效
            val chatType = param.args[1] as? Int ?: return@listeners
            if (chatType != 2) return@listeners // 2 = GROUP

            // 构建 @ 元素数组
            val atElements = buildAtElements(uins)
            if (atElements.isEmpty()) return@listeners

            // 插入到元素列表开头
            elements.addAll(0, atElements)
        }
        CacheConfig.setAtLockListenerHandle(handle)
    }

    override fun onUnload() {
        val handle = CacheConfig.getAtLockListenerHandle()
        if (handle > 0 && handle <= QQSendMsgListener.listeners.size) {
            QQSendMsgListener.listeners.remove(handle - 1)
        }
        CacheConfig.setAtLockListenerHandle(0)
    }

    private fun buildAtElements(uins: List<Long>): ArrayList<MsgElement> {
        val result = ArrayList<MsgElement>()
        for (uin in uins) {
            val elem = createAtElement(uin)
            if (elem != null) result.add(elem)
        }
        return result
    }

    private fun createAtElement(uin: Long): MsgElement? {
        return try {
            // 创建 TextElement 并设置 @ 相关字段
            val textElement = TextElement()
            textElement.setContent("")           // 内容为空
            textElement.setAtUid(uin)            // 设置 @ 的目标 UIN
            textElement.setAtType(2)             // 2 = @ 成员
            // atNtUid 如果有的话可以设置，这里暂不设置

            // 创建 MsgElement，elementType = 1 (文本)
            val msgElement = MsgElement()
            msgElement.setElementType(1)
            msgElement.setTextElement(textElement)
            msgElement
        } catch (e: Exception) {
            Logger.e("QQAtLock", "createAtElement failed", e)
            null
        }
    }

    companion object {
        @JvmStatic
        fun getAtLockUins(): List<Long> {
            val raw = ONOConf.getString("global", "atlock_uins", "")
            if (raw.isBlank()) return emptyList()
            return raw.split(",").mapNotNull { it.trim().toLongOrNull() }
        }

        @JvmStatic
        fun setAtLockUins(uins: List<Long>) {
            ONOConf.getDefaultConfig().edit()
                .putString("atlock_uins", uins.joinToString(","))
                .apply()
        }

        @JvmStatic
        fun isEnabled(): Boolean {
            return ONOConf.getBoolean("global", "atlock_enabled", false)
        }

        @JvmStatic
        fun setEnabled(enabled: Boolean) {
            ONOConf.getDefaultConfig().edit()
                .putBoolean("atlock_enabled", enabled)
                .apply()
        }
    }
}
