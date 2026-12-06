package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import com.tencent.qphone.base.remote.ToServiceMsg
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.protocol.QAtLockInjector
import moe.ono.util.Logger

@SuppressLint("DiscouragedApi")
@HookItem(path = "聊天与消息/@锁头", description = "开启后每条发出的消息（文字、图片、表情等）都会自动艾特指定的人\n在弹窗中配置 uin（QQ号），多个用英文逗号分隔\n* 仅群聊生效")
class QQAtLock : BaseClickableFunctionHookItem() {

    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        // MSF 层统一入口：所有 PbSendMsg 都会走 ToServiceMsg.putWupBuffer(byte[])
        // 在这里把 @ 元素追加到 3.1.2，普通消息和模块自己发的包都能覆盖到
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
