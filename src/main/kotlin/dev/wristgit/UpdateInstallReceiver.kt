package dev.wristgit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Receives the package installer's status for an in-app update. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure {
                        Toast.makeText(context, "无法打开系统安装确认", Toast.LENGTH_LONG).show()
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(context, "更新已安装，请重新打开应用", Toast.LENGTH_LONG).show()
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被阻止"
                    PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消"
                    PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效"
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "与已安装版本冲突"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "与当前系统不兼容"
                    else -> "安装失败"
                }
                Toast.makeText(context, if (detail.isBlank()) reason else "$reason：$detail",
                    Toast.LENGTH_LONG).show()
            }
        }
    }
}
