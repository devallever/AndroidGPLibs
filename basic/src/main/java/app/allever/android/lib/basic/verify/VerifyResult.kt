package app.allever.android.lib.basic.verify

/**
 * 正版校验结果
 */
enum class VerifyResult {
    /** 校验通过 */
    OK,

    /** 包名与正版不一致 */
    PACKAGE_MISMATCH,

    /** 签名与正版不一致 */
    SIGNATURE_MISMATCH,

    /** 版本号不属于官方已发布版本 */
    VERSION_MISMATCH
}
