package com.allever.android.lib.admob

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.util.DisplayMetrics
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import app.allever.android.lib.ad.R
import com.allever.android.lib.admob.config.AdConfigHelper
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterInside
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.unity3d.mediation.LevelPlay

/**
 * 对接sdk的广告加载管理类
 */
object AdManager {

    private var mAdConfig: IAdConfig = TestAdConfig()
    private lateinit var mContext: Application
    private var mInterAdCache: InterstitialAd? = null
    private var mOpenAdCache: AppOpenAd? = null
    private var mLoadingOpenAd = false
    private var mInterAdCacheTime = 0L
    private var mOpenAdCacheTime = 0L
    private const val CACHE_TIME_OUT =  45 * 60 * 1000L

    private var skipInterAd = false

    /** Premium 用户免广告开关，由业务层主动推送订阅状态 */
    @Volatile
    private var isPremiumUser = false

    /**
     * 更新会员状态，Premium 用户自动跳过所有广告。
     * 由业务层（BillingManager）主动调用，模块解耦。
     */
    fun updatePremiumStatus(isPremium: Boolean) {
        this.isPremiumUser = isPremium
        log("updatePremiumStatus: isPremium=$isPremium")
        if (isPremium) {
            // 清掉已缓存的广告对象，节省内存
            mInterAdCache = null
            mOpenAdCache = null
            mNativeBannerCache.values.forEach { it.destroy() }
            mNativeBannerCache.clear()
        }
    }

    /** ====== 插页广告频率控制 (AdMob 政策合规) ====== */

    /** 单个 Session 内插页广告展示上限 */
    private const val MAX_INTER_PER_SESSION = 4

    /** 上次插页广告展示的时间戳 */
    private var mLastInterShowTime = 0L

    /** 当前 Session 内插页广告已展示次数 */
    private var mSessionInterShowCount = 0

    /** ====== 原生广告加载频率控制 ====== */

    /** 上次原生广告加载成功的时间戳 */
    private var mLastNativeLoadTime = 0L

    private var isInit = false
    private var isLoadingInter = false
    private var isLoadingNative = false
    private var isLoadingReward = false

    /**
     * 重置频率控制状态（在 App 从后台恢复时调用，开启新 Session）
     */
    fun resetInterFreqControl() {
        mLastInterShowTime = 0L
        mSessionInterShowCount = 0
        mLastNativeLoadTime = 0L
    }

    /**
     * 检查当前是否允许展示插页广告
     * @param skipFreqCheck 是否跳过频率检查（特殊场景，默认 false）
     */
    private fun canShowInter(skipFreqCheck: Boolean = false): Boolean {
        if (skipFreqCheck) return true

        val now = System.currentTimeMillis()
        val intervalMs = AdConfigHelper.getIntervalMs(IAdConfig.INTER_AD)
        val elapsed = now - mLastInterShowTime

        // 检查间隔
        if (mLastInterShowTime > 0 && elapsed < intervalMs) {
            val remaining = (intervalMs - elapsed) / 1000
            log("InterFreq: 距上次展示不足 ${intervalMs / 1000} 秒，剩余 ${remaining}s，跳过")
            return false
        }

        // 检查 Session 上限
//        if (mSessionInterShowCount >= MAX_INTER_PER_SESSION) {
//            log("InterFreq: 当前 Session 已展示 ${mSessionInterShowCount} 次，达到上限 $MAX_INTER_PER_SESSION，跳过")
//            return false
//        }
        return true
    }

    /**
     * 检查当前是否允许加载原生广告
     * @param skipIntervalCheck 是否跳过间隔检查（特殊场景，默认 true）
     */
    private fun canLoadNative(skipIntervalCheck: Boolean = true): Boolean {
        if (skipIntervalCheck) return true

        val now = System.currentTimeMillis()
        val intervalMs = AdConfigHelper.getIntervalMs(IAdConfig.NATIVE_AD)
        val elapsed = now - mLastNativeLoadTime

        if (mLastNativeLoadTime > 0 && elapsed < intervalMs) {
            val remaining = (intervalMs - elapsed) / 1000
            log("NativeFreq: 距上次加载不足 ${intervalMs / 1000} 秒，剩余 ${remaining}s，跳过")
            return false
        }

        return true
    }

    fun initPre(adConfig: IAdConfig, context: Application, skipInterAd: Boolean = false) {
        log("init")
        mContext = context
        mAdConfig = adConfig
        this.skipInterAd = skipInterAd
        LevelPlay.setMetaData("do_not_sell", "true")
//        LevelPlay.validateIntegration(context)
    }

    fun init(adConfig: IAdConfig, context: Application, block: (() -> Unit)? = null, skipInterAd: Boolean = false) {
        LevelPlay.setMetaData("do_not_sell", "true")
//        LevelPlay.validateIntegration(context)
        mAdConfig = adConfig
        mContext = context
        this.skipInterAd = skipInterAd
        if (isInit) {
            block?.invoke()
            return
        }
        log("init with config")
        MobileAds.initialize(context) {
            log("MobileAds: 初始化成功")
            isInit = true
            justLoadInter()
//            justLoadOpen()
            block?.invoke()
        }
    }

    fun isInitSuccess(): Boolean {
        return isInit
    }

    fun loadRewardedAd(
        activity: Activity,
        adCallback: AdCallback? = null
    ) {
        // 远程配置关闭激励广告
        if (!AdConfigHelper.isEnabled(IAdConfig.REWARD_AD)) {
            log("rewardedAd: 远程配置已关闭")
            adCallback?.onAdFailLoad()
            return
        }
        val adId = mAdConfig.getAdId(IAdConfig.REWARD_AD)
        log("Loading rewarded ad: $adId")

        if (isLoadingReward) {
            log("rewardedAd: 正在加载中...，不需要重复加载")
            return
        }
        isLoadingReward = true

        val adRequest = AdRequest.Builder().build()
        var rewarded = false

        RewardedAd.load(activity, adId, adRequest, object : RewardedAdLoadCallback() {
            override fun onAdFailedToLoad(adError: LoadAdError) {
                logE("rewardedAd加载失败[${adId}]： -> ${adError.code}: ${adError.message}")
                isLoadingReward = false
                adCallback?.onAdFailLoad()
            }

            override fun onAdLoaded(ad: RewardedAd) {
                ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                    override fun onAdDismissedFullScreenContent() {
                        log("rewardedAd: 关闭, rewarded=$rewarded")
                        adCallback?.onAdDismiss(rewarded)
                    }

                    override fun onAdShowedFullScreenContent() {
                        log("rewardedAd: 展示")
                        adCallback?.onAdShow()
                    }

                    override fun onAdClicked() {
                        log("rewardedAd: 点击")
                        adCallback?.onAdClick()
                    }

                    override fun onAdFailedToShowFullScreenContent(p0: AdError) {
                        logE("rewardedAd: 展示失败 -> ${p0.code}: ${p0.message}")
                        adCallback?.onAdFailLoad()
                    }
                }

                // 广告已就绪，先通知外部（关闭 loading），再展示
                adCallback?.onAdLoaded()
                isLoadingReward = false
                ad.show(activity) {
                    log("rewardedAd: 获得奖励")
                    rewarded = true
                }
            }
        })
    }

    fun justLoadInter() {
        if (isPremiumUser) return
        // 远程配置关闭插页广告
        if (!AdConfigHelper.isEnabled(IAdConfig.INTER_AD)) {
            return
        }
        if (skipInterAd) {
            return
        }
        val cacheTime = System.currentTimeMillis() - mInterAdCacheTime
        if (mInterAdCache != null && cacheTime < CACHE_TIME_OUT) {
            return
        }

        if (isLoadingInter) {
            log("interAd: 正在加载中...，不需要重复加载")
            return
        }

        mInterAdCache = null

        val adRequest = AdRequest.Builder().build()

        isLoadingInter = true
        val adId = mAdConfig.getAdId(IAdConfig.INTER_AD)
        InterstitialAd.load(
            mContext,
            adId,
            adRequest,
            object : InterstitialAdLoadCallback() {
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logE("interAd加载失败[${adId}]： -> ${adError.code}")
                    isLoadingInter = false
                }

                override fun onAdLoaded(interstitialAd: InterstitialAd) {
                    log("interAd: 加载成功")
                    mInterAdCache = interstitialAd
                    mInterAdCacheTime = System.currentTimeMillis()
                    log("interAd: 缓存成功")
                    isLoadingInter = false
                }
            })
    }

    fun loadOpen(activity: Activity, adCallback: AdCallback? = null) {
        log("进入开屏广告loadOpen")
        if (isPremiumUser) { adCallback?.onAdFailLoad(); return }
        // 远程配置关闭开屏广告
        if (!AdConfigHelper.isEnabled(IAdConfig.OPEN_AD)) {
            log("openAd: 远程配置已关闭")
            adCallback?.onAdFailLoad()
            return
        }
        if (!isInit) {
            adCallback?.onAdFailLoad()
            return
        }

        //缓存
        if (mOpenAdCache != null && System.currentTimeMillis() - mOpenAdCacheTime < CACHE_TIME_OUT) {
            log("openAd: 缓存已存在，直接展示")
            mOpenAdCache?.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    log("openAd: 关闭")
                    adCallback?.onAdDismiss(false)
                    mOpenAdCache = null
                }
            }
            mOpenAdCache?.show(activity)
            return
        }

        val adRequest = AdRequest.Builder().build()

        val adId = mAdConfig.getAdId(IAdConfig.OPEN_AD)
        if (activity.isDestroyed || activity.isFinishing) return
        AppOpenAd.load(
            mContext,
            adId,
            adRequest,
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logE("openAd加载失败[${adId}]： -> ${adError.code}")
                    adCallback?.onAdFailLoad()
                }

                override fun onAdLoaded(appOpenAd: AppOpenAd) {
                    log("openAd: 加载成功")
                    mOpenAdCache = appOpenAd
                    mOpenAdCacheTime = System.currentTimeMillis()
                    appOpenAd.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdDismissedFullScreenContent() {
                            log("openAd: 关闭")
                            adCallback?.onAdDismiss(false)
                            mOpenAdCache = null
                        }

                        override fun onAdFailedToShowFullScreenContent(p0: AdError) {
                            logE("openAd: 展示失败 -> ${p0.code}: ${p0.message}")
                            adCallback?.onAdFailLoad()
                        }

                        override fun onAdImpression() {
                            log("openAd: 展示")
                            adCallback?.onAdShow()
                        }
                    }
                    if (activity.isDestroyed || activity.isFinishing) return
                    appOpenAd.show(activity)
                }
            })
    }

    fun justLoadOpen() {
        if (isPremiumUser) return
        // 远程配置关闭开屏广告
        if (!AdConfigHelper.isEnabled(IAdConfig.OPEN_AD)) {
            return
        }
        if (mLoadingOpenAd) {
            log("openAd: 正在加载中...，不需要重复加载")
            return
        }
        val cacheTime = System.currentTimeMillis() - mOpenAdCacheTime
        if (mOpenAdCache != null && cacheTime < CACHE_TIME_OUT) {
            return
        }

        mLoadingOpenAd = true
        mOpenAdCache = null

        val adRequest = AdRequest.Builder().build()

        val adId = mAdConfig.getAdId(IAdConfig.OPEN_AD)
        AppOpenAd.load(
            mContext,
            adId,
            adRequest,
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logE("openAd加载失败[${adId}]： -> ${adError.code}")
                    mLoadingOpenAd = false
                }

                override fun onAdLoaded(appOpenAd: AppOpenAd) {
                    log("openAd: 加载成功")
                    mOpenAdCache = appOpenAd
                    mOpenAdCacheTime = System.currentTimeMillis()
                    log("openAd: 缓存成功")
                    mLoadingOpenAd = false
                }
            })
    }

    fun canShowInterAd() : Boolean {
        if (isPremiumUser) return false
        return mInterAdCache != null && !skipInterAd && canShowInter(false)
    }

    /**
     * AdMob 插页不可用时执行兜底回调，未配置兜底则直接执行结束回调
     */
    private fun fallbackOrNext(onFallback: (() -> Unit)?, next: () -> Unit) {
        if (onFallback == null) {
            next.invoke()
            return
        }
        // 本地插页同样计入频率控制
        mLastInterShowTime = System.currentTimeMillis()
        mSessionInterShowCount++
        log("InterAd: AdMob 插页不可用，展示本地插页")
        onFallback.invoke()
    }

    /**
     * 展示插页广告
     * @param activity 当前 Activity
     * @param skipAd 是否跳过广告（业务层控制，如订阅用户免广告）
     * @param skipFreqCheck 是否跳过频率控制（默认 false，一般不需要）
     * @param onFallback AdMob 插页不可用或展示失败时的兜底回调（如展示本地插页）
     * @param next 广告关闭或跳过后的回调
     */
    fun showInter(
        activity: Activity,
        skipAd: Boolean = false,
        skipFreqCheck: Boolean = false,
        onFallback: (() -> Unit)? = null,
        next: () -> Unit
    ) {
        // Premium 用户免广告
        if (isPremiumUser) {
            next.invoke()
            return
        }

        // 远程配置关闭插页广告，本地插页也不再兜底
        if (!AdConfigHelper.isEnabled(IAdConfig.INTER_AD)) {
            log("InterAd: 远程配置已关闭，跳过")
            next.invoke()
            return
        }

        // 业务层跳过
        if (skipAd) {
            next.invoke()
            return
        }

        // 频率控制检查（AdMob 政策合规）
        if (!canShowInter(skipFreqCheck)) {
            log("InterFreq: 频率控制拦截，跳过插页广告")
            next.invoke()
            return
        }

        // Activity 状态检查
        if (activity.isFinishing || activity.isDestroyed) {
            log("InterAdCache: Activity 已销毁，跳过展示")
            next.invoke()
            return
        }

        // 缓存为空 → 加载并执行兜底/结束回调
        if (mInterAdCache == null) {
            justLoadInter()
            log("InterAdCache: 缓存中无广告, 加载广告")
            fallbackOrNext(onFallback, next)
            return
        }

        val cacheTime = System.currentTimeMillis() - mInterAdCacheTime
        if (cacheTime > CACHE_TIME_OUT) {
            log("InterAdCache: 缓存已过期，加载广告")
            mInterAdCache = null
            justLoadInter()
            fallbackOrNext(onFallback, next)
            return
        }

        log("使用InterAdCache")

        // 记录本次展示时间和次数
        mLastInterShowTime = System.currentTimeMillis()
        mSessionInterShowCount++
        log("InterFreq: 已展示，当前 Session 第 ${mSessionInterShowCount} 次")

        mInterAdCache?.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                log("InterAdCache: 关闭")
                mInterAdCache = null
                next()
                justLoadInter()
            }

            override fun onAdFailedToShowFullScreenContent(p0: AdError) {
                log("InterAdCache: 显示失败")
                // 展示失败时不累计次数，回滚
                mSessionInterShowCount = (mSessionInterShowCount - 1).coerceAtLeast(0)
                mInterAdCache = null
                fallbackOrNext(onFallback, next)
                justLoadInter()
            }
        }
        mInterAdCache?.show(activity)
    }

    fun showOpen(
        activity: Activity,
        next: () -> Unit
    ) {
        if (isPremiumUser) { next.invoke(); return }

        // 远程配置关闭开屏广告
        if (!AdConfigHelper.isEnabled(IAdConfig.OPEN_AD)) {
            log("OpenAd: 远程配置已关闭，跳过展示")
            next.invoke()
            return
        }

        // Activity 状态检查
        if (activity.isFinishing || activity.isDestroyed) {
            log("OpenAd: Activity 已销毁，跳过展示")
            next.invoke()
            return
        }

        // 缓存为空 → 加载并直接执行 next
        if (mOpenAdCache == null) {
            justLoadOpen()
            log("OpenAd: 缓存中无广告, 加载广告")
            next.invoke()
            return
        }

        val cacheTime = System.currentTimeMillis() - mOpenAdCacheTime
        if (cacheTime > CACHE_TIME_OUT) {
            log("OpenAd: 缓存已过期，加载广告")
            mOpenAdCache = null
            justLoadOpen()
            next.invoke()
            return
        }

        log("使用OpenAdCache")

        mOpenAdCache?.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                log("OpenAd: 关闭")
                mOpenAdCache = null
                next()
                justLoadOpen()
            }

            override fun onAdFailedToShowFullScreenContent(p0: AdError) {
                log("OpenAd: 显示失败")
                // 展示失败时不累计次数，回滚
                mSessionInterShowCount = (mSessionInterShowCount - 1).coerceAtLeast(0)
                mOpenAdCache = null
                next()
                justLoadOpen()
            }
        }
        mOpenAdCache?.show(activity)
    }

    fun loadBanner(bannerContainer: ViewGroup): AdView? {
        if (isPremiumUser) return null
        // 远程配置关闭横幅广告
        if (!AdConfigHelper.isEnabled(IAdConfig.BANNER_AD)) {
            log("bannerAd: 远程配置已关闭")
            return null
        }
        val mBannerAd = AdView(bannerContainer.context)
        val autoAdWidth = getScreenWidth(bannerContainer.context)
        mBannerAd.setAdSize(
            AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(
                bannerContainer.context,
                autoAdWidth
            )
        )
        val adId = mAdConfig.getAdId(IAdConfig.BANNER_AD)
        mBannerAd.adUnitId = adId

        mBannerAd.adListener = object : AdListener() {
            override fun onAdLoaded() {
                bannerContainer.addView(mBannerAd)
                log("加载成功")
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                logE("加载失败[${adId}]：${error.code} -> ${error.message}")
            }
        }

        val adRequest = AdRequest.Builder().build()
        mBannerAd.loadAd(adRequest)
        return mBannerAd
    }

    fun resumeBanner(viewGroup: ViewGroup) {
        for (i in 0 until  viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child is AdView) {
                child.resume()
            }
        }
    }

    fun pauseBanner(viewGroup: ViewGroup) {
        for (i in 0 until  viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child is AdView) {
                child.pause()
            }
        }
    }

    fun destroyBanner(viewGroup: ViewGroup) {
        for (i in 0 until  viewGroup.childCount) {
            val child = viewGroup.getChildAt(i)
            if (child is AdView) {
                child.destroy()
            }
        }
        viewGroup.removeAllViews()
    }

    fun loadInter(block: (interstitialAd: InterstitialAd) -> Unit) {
        if (isPremiumUser) return
        // 远程配置关闭插页广告
        if (!AdConfigHelper.isEnabled(IAdConfig.INTER_AD)) {
            return
        }
        if (skipInterAd) {
            return
        }

        if (isLoadingInter) {
            log("interAd: 正在加载中...，不需要重复加载")
            return
        }
        isLoadingInter = true

        val adRequest = AdRequest.Builder().build()

        InterstitialAd.load(
            mContext,
            mAdConfig.getAdId(IAdConfig.INTER_AD),
            adRequest,
            object : InterstitialAdLoadCallback() {
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logE("interAd: 加载失败 -> ${adError.code}")
                    isLoadingInter = false
                }

                override fun onAdLoaded(interstitialAd: InterstitialAd) {
                    log("interAd: 加载成功")
                    mInterAdCache = interstitialAd
                    mInterAdCacheTime = System.currentTimeMillis()
                    isLoadingInter = false
                    block.invoke(interstitialAd)
                }
            })
    }

    fun loadInter(adCallback: AdCallback? = null) {
        if (isPremiumUser) { adCallback?.onAdFailLoad(); return }
        // 远程配置关闭插页广告
        if (!AdConfigHelper.isEnabled(IAdConfig.INTER_AD)) {
            log("interAd: 远程配置已关闭")
            adCallback?.onAdFailLoad()
            return
        }
        val cacheTime = System.currentTimeMillis() - mInterAdCacheTime
        if (mInterAdCache != null && cacheTime < CACHE_TIME_OUT) {
            log("interAd: 缓存未过期，使用缓存")
            adCallback?.onAdLoaded()
            return
        }

        if (isLoadingInter) {
            log("interAd: 正在加载中...，不需要重复加载")
            return
        }
        isLoadingInter = true
        val adRequest = AdRequest.Builder().build()

        val adId = mAdConfig.getAdId(IAdConfig.INTER_AD)
        InterstitialAd.load(
            mContext,
            adId,
            adRequest,
            object : InterstitialAdLoadCallback() {
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logE("interAd加载失败[${adId}] -> ${adError.code}")
                    isLoadingInter = false
                    adCallback?.onAdFailLoad()
                }

                override fun onAdLoaded(interstitialAd: InterstitialAd) {
                    log("interAd: 加载成功")
                    mInterAdCache = interstitialAd
                    mInterAdCacheTime = System.currentTimeMillis()
                    isLoadingInter = false
                    adCallback?.onAdLoaded()
                }
            })
    }

    fun showInter(activity: Activity, adCallback: AdCallback? = null) {
        if (isPremiumUser) { adCallback?.onAdDismiss(false); return }
        // 远程配置关闭插页广告
        if (!AdConfigHelper.isEnabled(IAdConfig.INTER_AD)) {
            log("interAd: 远程配置已关闭")
            adCallback?.onAdFailLoad()
            return
        }
        val cacheTime = System.currentTimeMillis() - mInterAdCacheTime
        if (mInterAdCache != null && cacheTime < CACHE_TIME_OUT) {
            log("interAd: 缓存未过期，使用缓存")
            mInterAdCache?.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdDismissedFullScreenContent() {
                    log("interAd: 关闭")
                    adCallback?.onAdDismiss(false)
                    mInterAdCache = null
                }

                override fun onAdFailedToShowFullScreenContent(p0: AdError) {
                    log("interAd: 显示失败")
                    adCallback?.onAdFailLoad()
                }
            }
            mInterAdCache?.show(activity)
        } else {
            adCallback?.onAdFailLoad()
        }
    }

    private var mNativeBannerCache = mutableMapOf<String, NativeAd>()
    private var mNativeBannerGroup = mutableMapOf<String, ViewGroup>()
    fun loadNativeAd(
        viewGroup: ViewGroup,
        page: String,
        adLayoutId: Int = R.layout.ad_native_banner_normal,
        skipIntervalCheck: Boolean = false,
        adCallback: AdCallback? = null
    ) {
        // Premium 用户清除已有原生广告，直接跳过
        if (isPremiumUser) {
            destroyNativeAd(page)
            return
        }

        // 远程配置关闭原生广告，连同本地兜底一起跳过
        if (!AdConfigHelper.isEnabled(IAdConfig.NATIVE_AD)) {
            log("NativeAd: 远程配置已关闭, page=$page")
            destroyNativeAd(page)
            return
        }

        // 间隔检查 —— 必须在 destroyNativeAd 之前，避免跳过加载时把现有广告也清掉
        if (!canLoadNative(skipIntervalCheck)) {
            log("NativeFreq: 跳过 loadNativeAd(page=$page)")
//            adCallback?.onAdFailLoad()
            return
        }

        // 同一 page 重新绑定到新容器时，先清理旧容器，避免旧广告残留在别处
        mNativeBannerGroup[page]?.takeIf { it !== viewGroup }?.let { prevGroup ->
            mNativeBannerCache.remove(page)?.destroy()
            prevGroup.removeAllViews()
        }

        // 不立即清空 View：保留旧广告展示，等新广告就绪后再交叉淡入淡出
        val oldNativeAd = mNativeBannerCache[page]
        mNativeBannerGroup[page] = viewGroup
        val adId = mAdConfig.getAdId(IAdConfig.NATIVE_AD)
        val adLoader = AdLoader.Builder(viewGroup.context, adId)
            .forNativeAd { nativeAd ->
                log("forNativeAd")
                mNativeBannerCache[page] = nativeAd
                // 仅在广告成功加载时更新时间戳，失败不占用间隔
                mLastNativeLoadTime = System.currentTimeMillis()
                val adView = LayoutInflater.from(viewGroup.context)
                    .inflate(adLayoutId, null) as NativeAdView
                setNativeAdViewContent(nativeAd, adView)
                replaceWithFade(viewGroup, adView) {
                    // 过渡结束后再销毁旧广告，避免旧广告提前失效导致画面闪烁
                    oldNativeAd?.takeIf { it !== nativeAd }?.destroy()
                }
            }
            .withAdListener(object : AdListener() {
                override fun onAdLoaded() {
                    log("nativeBanner加载成功")
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    logE("nativeBanner[${adId}]加载失败 ${error.code} -> ${error.message}")
                    adCallback?.onAdFailLoad()
                }
            })
            .build()
        adLoader.loadAd(AdRequest.Builder().build())

    }

    fun resumeNativeBanner(page: String) {
        destroyNativeAd(page)
        mNativeBannerGroup[page]?.let {
            // resume 是主动刷新场景，跳过间隔检查
            loadNativeAd(it, page)
        }
    }

    fun destroyNativeAd(page: String) {
        mNativeBannerCache.remove(page)?.destroy()
        mNativeBannerGroup.remove(page)?.removeAllViews()
    }

    /**
     * 交叉淡入淡出替换容器内容。
     * 旧 View 淡出的同时新 View 淡入；当容器高度为 wrap_content 时,
     * 同步平滑过渡容器高度，避免新旧广告高度不同造成跳动。
     *
     * @param onEnd 过渡结束（新 View 完全显示）后的回调
     */
    fun replaceWithFade(
        container: ViewGroup,
        newView: View,
        duration: Long = 1000L,
        onEnd: (() -> Unit)? = null
    ) {
        val oldViews = (0 until container.childCount).map { container.getChildAt(it) }

        // 没有旧内容或容器未挂载时直接替换，不做动画
        if (oldViews.isEmpty() || !container.isAttachedToWindow) {
            container.removeAllViews()
            newView.alpha = 1f
            container.addView(newView)
            onEnd?.invoke()
            return
        }

        val lp = container.layoutParams
        val oldHeight = container.height
        val canAnimateHeight = lp != null &&
                lp.height == ViewGroup.LayoutParams.WRAP_CONTENT &&
                oldHeight > 0

        // 先按容器可用宽度测量新 View 的自然高度，作为高度动画的目标值
        var newHeight = 0
        if (canAnimateHeight) {
            val contentWidth = container.width - container.paddingLeft - container.paddingRight
            if (contentWidth > 0) {
                newView.measure(
                    View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                newHeight = newView.measuredHeight +
                        container.paddingTop + container.paddingBottom
            }
        }

        // 锁定当前高度，避免新 View 加入的瞬间把容器直接撑到新高度
        if (canAnimateHeight && newHeight > 0) {
            lp.height = oldHeight
        }

        newView.alpha = 0f
        container.addView(newView)
        newView.animate().alpha(1f).setDuration(duration).withEndAction {
            onEnd?.invoke()
        }.start()
        oldViews.forEach { old ->
            old.animate().alpha(0f).setDuration(duration).withEndAction {
                container.removeView(old)
            }.start()
        }

        if (canAnimateHeight && newHeight > 0 && newHeight != oldHeight) {
            ValueAnimator.ofInt(oldHeight, newHeight).apply {
                this.duration = duration
                addUpdateListener { animator ->
                    lp.height = animator.animatedValue as Int
                    container.layoutParams = lp
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        container.layoutParams = lp
                    }
                })
                start()
            }
        }
    }

    private fun setNativeAdViewContent(nativeAd: NativeAd, adNativeView: NativeAdView) {
        val adBody = adNativeView.findViewById<TextView>(R.id.ad_body)
        val adHeadline = adNativeView.findViewById<TextView>(R.id.ad_headline)
        val adIcon = adNativeView.findViewById<ImageView>(R.id.ad_icon)
        val adCta = adNativeView.findViewById<Button>(R.id.ad_cta)
        val adMedia = adNativeView.findViewById<MediaView>(R.id.ad_media)
        val adStore = adNativeView.findViewById<TextView>(R.id.ad_store)
        val adPrice = adNativeView.findViewById<TextView>(R.id.ad_price)
        adNativeView.bodyView = adBody
        adNativeView.iconView = adIcon
        adNativeView.headlineView = adHeadline
        adNativeView.callToActionView = adCta
        adNativeView.mediaView = adMedia
        adNativeView.storeView = adStore
        adNativeView.priceView = adPrice
        adBody.text = nativeAd.body
        adHeadline.text = nativeAd.headline
        val activity = (adIcon?.context as? Activity)
        if (activity?.isFinishing == true || activity?.isDestroyed == true) {
            return
        }
        Glide.with(adIcon!!).load(nativeAd.icon?.drawable)
            .transform(CenterInside(), RoundedCorners(8)).into(adIcon)
        adCta?.text = nativeAd.callToAction
        nativeAd.mediaContent?.let {
            adMedia?.setMediaContent(it)
        }
        adStore?.text = nativeAd.store
        adPrice?.text = nativeAd.price
        adNativeView.setNativeAd(nativeAd)
    }

    private fun log(msg: String) {
//        if (BuildConfig.DEBUG) {
            Log.d("ILogger", msg)
//        }
    }
    private fun logE(msg: String) {
//        if (BuildConfig.DEBUG) {
            Log.e("ILogger", msg)
//        }
    }

    private fun getScreenWidth(context: Context): Int {
        val display =
            (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
        val outMetrics = DisplayMetrics()
        display?.getMetrics(outMetrics)
        val density = outMetrics.density
        return (outMetrics.widthPixels / density).toInt()
    }
}