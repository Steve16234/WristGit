package dev.wristgit

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Receives the package installer's status for an in-app update. */
class UpdateInstallReceiver : BroadcastReceiver() {
    // PackageInstaller constants are inlined at compile time; this receiver only runs on API 21+.
    @SuppressLint("InlinedApi")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }.onFailure {
                        Toast.makeText(context, str(R.string.s_0748), Toast.LENGTH_LONG).show()
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(context, str(R.string.s_0749), Toast.LENGTH_LONG).show()
            else -> {
                val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> str(R.string.s_0750)
                    PackageInstaller.STATUS_FAILURE_ABORTED -> str(R.string.s_0751)
                    PackageInstaller.STATUS_FAILURE_INVALID -> str(R.string.s_0752)
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> str(R.string.s_0753)
                    PackageInstaller.STATUS_FAILURE_STORAGE -> str(R.string.s_0263)
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> str(R.string.s_0754)
                    else -> str(R.string.s_0755)
                }
                Toast.makeText(context, if (detail.isBlank()) reason else str(R.string.reason_with_detail, reason, detail),
                    Toast.LENGTH_LONG).show()
            }
        }
    }
}
