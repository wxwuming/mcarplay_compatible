/** remote 调试包的显式 ADB USB 媒体台架入口，保留调试构建与清单权限限制。 */
package com.mcarplay.app.bridge

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.mcarplay.app.BuildConfig
import com.mcarplay.app.MainActivity
import com.mcarplay.app.SessionController
import com.mcarplay.app.usb.UsbMediaEndpoint

/** 只供 adb 显式调用的 USB 媒体台架，DUMP 权限阻止普通应用调用；不自动建立 root gadget。 */
class UsbMediaBenchActivity : Activity() {
    /**
     * 处理具备清单 DUMP 权限的显式台架调用，不再依赖已移除的启动声明接受状态。
     * @param savedInstanceState 系统保存的 Activity 状态。
     * @return 无；只在调试构建启动或停止请求的台架会话，然后关闭入口界面。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) {
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }
        if (intent.getBooleanExtra("stop", false)) {
            SessionController.disconnect(this)
            finish()
            return
        }
        val endpoint =
            runCatching {
                UsbMediaEndpoint(
                    interfaceName = intent.getStringExtra("interface").orEmpty(),
                    address = intent.getStringExtra("host").orEmpty(),
                    port = intent.getIntExtra("port", 17000),
                    scopeId = intent.getIntExtra("scope", 0).takeIf { it != 0 },
                )
            }.getOrElse {
                Toast.makeText(this, "USB 台架参数无效：${it.message}", Toast.LENGTH_LONG).show()
                finish()
                return
            }
        // 仍在前台时启动 connectedDevice FGS，后续协议与媒体都在后台线程执行。
        runCatching {
            SessionController.startUsbMediaBench(
                this,
                endpoint,
                audioEnabled = intent.getBooleanExtra("audio", true),
            )
        }.onFailure {
            SessionController.appendLog("USB-BENCH: 启动失败：${it.message}")
            Toast.makeText(this, "USB 台架启动失败：${it.message}", Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
