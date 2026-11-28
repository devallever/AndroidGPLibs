package app.allever.android.lib.basic.ui.dialog

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Process
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import app.allever.android.lib.basic.R
import app.allever.android.lib.basic.core.log
import app.allever.android.lib.basic.core.logE
import app.allever.android.lib.basic.core.toast
import app.allever.android.lib.basic.databinding.DialogBasicGenuineWarningBinding

/**
 * 非正版警告弹窗
 *
 * 样式参考版本更新弹窗：
 * - 不可取消、拦截返回键
 * - 只能跳转 Google Play 下载正版，或退出应用
 */
class GenuineWarningDialog private constructor(
    private val activity: Activity
) {

    private val dialog: Dialog
    private val binding: DialogBasicGenuineWarningBinding =
        DialogBasicGenuineWarningBinding.inflate(LayoutInflater.from(activity))

    init {
        dialog = Dialog(activity).apply {
            setContentView(binding.root)
            setCancelable(false)
            setCanceledOnTouchOutside(false)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // 移除 Dialog decor 自带的默认阴影，只保留 CardView 的 elevation
            window?.decorView?.setBackgroundResource(0)
        }

        bind()
    }

    private fun bind() {
        val versionName = readVersionName()
        log("genuine: dialog bind, versionName=$versionName")
        if (versionName.isBlank()) {
            binding.tvVersionName.visibility = View.GONE
        } else {
            binding.tvVersionName.text =
                activity.getString(R.string.bc_genuine_version, versionName)
        }

        binding.btnDownload.setOnClickListener {
            jumpToPlay()
        }
        binding.btnExit.setOnClickListener {
            exitApp()
        }
    }

    private fun readVersionName(): String {
        return try {
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName.orEmpty()
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * 退出应用：关闭当前任务栈内所有页面并结束进程
     */
    private fun exitApp() {
        log("genuine: user exit app")
        dialog.dismiss()
        activity.finishAffinity()
        Process.killProcess(Process.myPid())
    }

    /**
     * 跳转 Google Play 本应用详情页，未安装商店时回退到网页版
     */
    private fun jumpToPlay() {
        val pkg = activity.packageName
        log("genuine: jump to Google Play, pkg=$pkg")
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).apply {
            setPackage("com.android.vending")
        }
        try {
            activity.startActivity(marketIntent)
            log("genuine: open market success")
            return
        } catch (e: Exception) {
            logE("genuine: open market failed -> ${e.message}")
        }

        try {
            activity.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
                )
            )
            log("genuine: open play web success")
        } catch (e: Exception) {
            logE("genuine: open play web failed -> ${e.message}")
            toast(activity.getString(R.string.bc_update_jump_failed))
        }
    }

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (dialog.isShowing) {
            log("genuine: dialog is showing, skip")
            return
        }
        log("genuine: dialog show")
        dialog.show()
        // Dialog 默认 wrap_content 会导致宽度过窄，这里强制宽度为屏幕的 99%，与更新弹窗一致
        dialog.window?.let { window ->
            val dm = activity.resources.displayMetrics
            val width = (dm.widthPixels * 0.99f).toInt()
            val lp = window.attributes
            lp.width = width
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT
            window.attributes = lp
        }
    }

    companion object {

        /**
         * 展示非正版警告弹窗
         *
         * @param activity 当前 Activity
         */
        fun show(activity: Activity) {
            GenuineWarningDialog(activity).show()
        }
    }
}
