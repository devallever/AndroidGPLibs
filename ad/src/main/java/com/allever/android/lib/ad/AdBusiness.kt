package com.allever.android.lib.ad

import android.app.Activity
import android.view.LayoutInflater
import android.view.ViewGroup
import app.allever.android.lib.ad.R
import app.allever.android.lib.ad.databinding.AdLocalNativeBinding
import app.allever.android.lib.recommend.data.RecommendHelper
import app.allever.android.lib.recommend.data.RecommendId
import app.allever.android.lib.recommend.util.RecommendUtils
import app.allever.android.lib.recommend.util.loadRound
import com.allever.android.lib.admob.AdCallback
import com.allever.android.lib.admob.AdManager
import com.allever.android.lib.admob.IAdConfig
import com.allever.android.lib.admob.config.AdConfigHelper

/**
 * 广告业务
 * 与AdManager的区别
 * AdManager是广告的管理类，负责广告的加载、展示、统计等
 * AdBusiness是广告的业务类，负责广告的业务逻辑，比如加载sdk广告失败，显示本地广告等
 */
object AdBusiness {
    private val localNativeCache by lazy { mutableMapOf<String, ViewGroup>() }

    /**
     * 展示插页广告
     * 优先展示 AdMob 插页广告，不可用（无缓存/展示失败）时展示本地插页广告页
     * @param activity 当前 Activity
     * @param skipAd 是否跳过广告（业务层控制，如订阅用户免广告）
     * @param skipFreqCheck 是否跳过频率控制（默认 false，一般不需要）
     * @param next 广告关闭或跳过后的回调
     */
    fun showInter(
        activity: Activity,
        skipAd: Boolean = false,
        skipFreqCheck: Boolean = false,
        next: () -> Unit
    ) {
        AdManager.showInter(
            activity = activity,
            skipAd = skipAd,
            skipFreqCheck = skipFreqCheck,
            onFallback = {
                val recommend = RecommendHelper.getRandomRecommendApp()
                if (recommend == null) {
                    RecommendUtils.log("localInterAd: 推荐数据为空，直接结束")
                    next()
                } else {
                    LocalInterAd.start(activity, recommend, next)
                }
            },
            next = next
        )
    }

    fun loadNativeAd(
        viewGroup: ViewGroup,
        page: String,
        adLayoutId: Int = R.layout.ad_native_banner_normal,
        skipIntervalCheck: Boolean = false
    ) {
        // 远程配置关闭原生广告，AdMob 与本地兜底卡片都不展示
        if (!AdConfigHelper.isEnabled(IAdConfig.NATIVE_AD)) {
            RecommendUtils.log("nativeAd: 远程配置已关闭, page=$page")
            destroyNativeAd(page)
            return
        }
        AdManager.loadNativeAd(
            viewGroup,
            page,
            adLayoutId,
            skipIntervalCheck,
            adCallback = object : AdCallback {
                override fun onAdFailLoad() {
                    loadLocalNativeAd(viewGroup, page)
                }
            })
    }

    fun loadLocalNativeAd(viewGroup: ViewGroup, page: String) {
        //加载失败，显示本地推荐广告
        val recommend = RecommendHelper.getRandomRecommendApp()
        recommend.iconUrl
        val binding = AdLocalNativeBinding.inflate(
            LayoutInflater.from(viewGroup.context),
            viewGroup,
            false
        )
        binding.adIcon.loadRound(RecommendId.getIconRes(recommend.id), 12f)
        binding.adHeadline.text = recommend.name
        binding.adBody.text = recommend.desc
        binding.root.setOnClickListener {
            RecommendUtils.jumpToAppStore(recommend.pkg)
        }
        binding.adCta.setOnClickListener {
            RecommendUtils.jumpToAppStore(recommend.pkg)
        }
        // 与 AdMob 原生广告一致，交叉淡入淡出替换，避免切换突兀
        AdManager.replaceWithFade(viewGroup, binding.root)
        localNativeCache[page] = viewGroup
    }

    fun destroyNativeAd(page: String) {
        AdManager.destroyNativeAd(page)
        localNativeCache.remove(page)
    }
}