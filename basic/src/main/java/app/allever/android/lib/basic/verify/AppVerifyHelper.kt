package app.allever.android.lib.basic.verify

import android.app.Activity
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import app.allever.android.lib.basic.core.log
import app.allever.android.lib.basic.ui.dialog.GenuineWarningDialog
import app.allever.android.lib.basic.update.VersionHelper
import java.security.MessageDigest
import java.util.Locale

/**
 * 正版校验
 *
 * 校验链路：
 * 1. 包名校验：与项目配置的正版包名比对，不一致直接判定非正版
 * 2. 签名校验：与项目配置的正版签名 SHA-256 比对，不一致直接判定非正版
 * 3. 版本号校验：
 *    - 远程 version.json 中的 verify.version_names 命中 → 通过
 *    - 远程白名单未命中或不可用 → 本地 1.0.x 规律校验（发版忘记更新配置的兜底）
 *
 * 包名、签名未配置时跳过对应校验并打日志，兼容暂未接入的项目。
 */
object AppVerifyHelper {

    /**
     * 所有应用通用的正版版本号规范：1.0.x
     * x 为任意位数的自然增长数字，不与 versionCode 关联
     */
    private val OFFICIAL_VERSION_REGEX = Regex("^1\\.0\\.\\d+$")

    private var appContext: Context? = null
    private var officialPackageName = ""
    private var officialSignatureSha256: List<String> = emptyList()

    @Volatile
    private var isInit = false

    /** 校验结果缓存，同一进程只校验一次 */
    @Volatile
    private var checkedResult: VerifyResult? = null

    /** 是否已经弹过警告，避免重复弹窗 */
    @Volatile
    private var warned = false

    /**
     * 初始化校验配置
     *
     * @param context 任意 context，内部使用 applicationContext
     * @param officialPackageName 正版包名，为空时跳过包名校验
     * @param officialSignatureSha256 正版签名证书 SHA-256 列表（支持大小写、带冒号格式），为空时跳过签名校验
     */
    fun init(
        context: Context,
        officialPackageName: String = "",
        officialSignatureSha256: List<String> = emptyList()
    ) {
        if (isInit) {
            log("verify: already init, skip")
            return
        }
        isInit = true

        appContext = context.applicationContext
        this.officialPackageName = officialPackageName
        this.officialSignatureSha256 = officialSignatureSha256
            .map { normalizeSignature(it) }
            .filter { it.isNotEmpty() }

        if (this.officialPackageName.isBlank()) {
            log("verify: officialPackageName is empty, package check skipped")
        }
        if (this.officialSignatureSha256.isEmpty()) {
            log("verify: officialSignatureSha256 is empty, signature check skipped")
        }
        log(
            "verify: init, officialPackageName=$officialPackageName, " +
                "signatureCount=${this.officialSignatureSha256.size}"
        )
    }

    /**
     * 执行正版校验（带缓存，同一进程只校验一次）
     */
    fun check(): VerifyResult {
        checkedResult?.let {
            log("verify: use cached result, result=$it")
            return it
        }
        val result = doCheck()
        checkedResult = result
        log("verify: check finished, result=$result")
        return result
    }

    /**
     * 校验并在非正版时弹警告弹窗
     *
     * 弹窗不可取消，只能跳转 Google Play 或退出应用。
     *
     * @return 是否弹出了非正版警告
     */
    fun checkAndWarn(activity: Activity): Boolean {
        val result = check()
        if (result == VerifyResult.OK) return false
        if (warned) {
            log("verify: already warned, skip")
            return true
        }
        if (activity.isFinishing || activity.isDestroyed) {
            log("verify: activity is finishing or destroyed, skip warning")
            return false
        }

        warned = true
        log("verify: show genuine warning, result=$result")
        GenuineWarningDialog.show(activity)
        return true
    }

    private fun doCheck(): VerifyResult {
        val context = appContext ?: run {
            log("verify: not init, skip")
            return VerifyResult.OK
        }

        val packageInfo = readPackageInfo(context) ?: run {
            // 读取失败时放行，避免误伤正版用户
            log("verify: read package info failed, skip")
            return VerifyResult.OK
        }
        val versionName = packageInfo.versionName?.trim().orEmpty()
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)
        log(
            "verify: start, packageName=${context.packageName}, " +
                "versionName=$versionName, versionCode=$versionCode"
        )

        // 1. 包名校验
        if (officialPackageName.isNotBlank() && context.packageName != officialPackageName) {
            log(
                "verify: package mismatch, current=${context.packageName}, " +
                    "official=$officialPackageName"
            )
            return VerifyResult.PACKAGE_MISMATCH
        }

        // 2. 签名校验
        if (officialSignatureSha256.isNotEmpty()) {
            val currentSignatures = readSignatureSha256(packageInfo)
            val matched = currentSignatures.any { officialSignatureSha256.contains(it) }
            if (!matched) {
                log("verify: signature mismatch, current=$currentSignatures")
                return VerifyResult.SIGNATURE_MISMATCH
            }
            log("verify: signature ok, count=${currentSignatures.size}")
        }

        // 3. 版本号校验
        return verifyVersion(versionName, versionCode)
    }

    /**
     * 版本号校验：远程白名单优先，未命中或不可用时回退本地 1.0.x 规律
     */
    private fun verifyVersion(versionName: String, versionCode: Long): VerifyResult {
        val remoteVersionNames = VersionHelper.versionInfo.verify?.versionNames.orEmpty()

        if (remoteVersionNames.isNotEmpty() && remoteVersionNames.contains(versionName)) {
            log("verify: version ok, source=remote, name=$versionName, code=$versionCode")
            return VerifyResult.OK
        }

        if (OFFICIAL_VERSION_REGEX.matches(versionName)) {
            log(
                "verify: version ok, source=local_fallback, name=$versionName, code=$versionCode, " +
                    "remoteSize=${remoteVersionNames.size}"
            )
            return VerifyResult.OK
        }

        log(
            "verify: version mismatch, name=$versionName, code=$versionCode, " +
                "remoteSize=${remoteVersionNames.size}"
        )
        return VerifyResult.VERSION_MISMATCH
    }

    @Suppress("DEPRECATION")
    private fun readPackageInfo(context: Context): PackageInfo? {
        return try {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            context.packageManager.getPackageInfo(context.packageName, flags)
        } catch (e: Exception) {
            log("verify: read package info failed -> ${e.message}")
            null
        }
    }

    /**
     * 读取当前安装包的签名 SHA-256
     */
    private fun readSignatureSha256(packageInfo: PackageInfo): List<String> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.signingInfo?.apkContentsSigners
                    ?.map { sha256(it.toByteArray()) }
                    .orEmpty()
            } else {
                @Suppress("DEPRECATION")
                packageInfo.signatures?.map { sha256(it.toByteArray()) }.orEmpty()
            }
        } catch (e: Exception) {
            log("verify: read signature failed -> ${e.message}")
            emptyList()
        }
    }

    /** 统一签名格式：去掉冒号、空格并转大写，便于与配置比对 */
    private fun normalizeSignature(signature: String): String {
        return signature.replace(":", "").replace(" ", "").uppercase(Locale.ROOT)
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02X".format(it) }
    }
}
