package com.example.piliplus.nativeapp

internal object DmLayoutPrefs {
    private val group = SettingsGroup.DANMAKU
    val fullscreen = ScaleField(group, "danmakuFontScaleFS", "全屏弹幕字号缩放", 1.2f, .5f..3f)
    val fixedSpeed = Flag(group, "danmakuFixedV", "滚动弹幕固定速度", false, "不同长度的弹幕以相同速度移动")
    val scrollPinned = Flag(group, "danmakuStatic2Scroll", "固定弹幕转滚动", false)
    val dense = Flag(group, "danmakuMassiveMode", "海量弹幕模式", false, "缩小弹幕间距，轨道满时仍跳过会重叠的弹幕")
    val weight = Option(group, "danmakuFontWeight", "弹幕字重", 5, (0..8).associateWith { ((it + 1) * 100).toString() })
    val fields = listOf(fullscreen, fixedSpeed, scrollPinned, dense, weight)
}

internal object LivePrefs {
    private val group = SettingsGroup.VIDEO
    private val quality = linkedMapOf(80 to "流畅", 150 to "高清", 250 to "超清", 400 to "蓝光",
        10000 to "原画", 15000 to "2K", 20000 to "4K", 25000 to "4K 原画", 30000 to "杜比")
    val normal = Option(group, "liveQuality", "直播默认画质", 10000, quality, "下次打开直播间时请求，以服务实际允许的画质为准")
    val mobile = Option(group, "liveQualityCellular", "蜂窝网络直播默认画质", 250, quality, "蜂窝网络下首次打开直播间时使用")
    val stream = Choice(group, "liveStream", "直播协议和编码", "",
        linkedMapOf("" to "服务默认", "ts/avc" to "HLS · TS · AVC", "flv/avc" to "FLV · AVC",
            "fmp4/avc" to "HLS · fMP4 · AVC", "ts/hevc" to "HLS · TS · HEVC",
            "fmp4/hevc" to "HLS · fMP4 · HEVC", "fmp4/av1" to "HLS · fMP4 · AV1"),
        "只选择服务已提供且设备可解码的线路")
    val cdn = NumberField(group, "nativeLiveCdnIndex", "直播 CDN 设置", 0, 0..32, "号",
        "首选同协议、封装和编码内的线路序号。0 或序号不可用时跟随服务，不替换签名地址")
    val mb = NumberField(group, "liveBufferSize", "直播缓冲大小", 0, 0..128, "MB", "Media3 目标缓冲大小。留用默认播放器或手动设 0 跟随普通缓冲的两倍，上限 128 MB")
    val seconds = NumberField(group, "liveBufferSec", "直播缓冲时长", 0, 0..120, "秒", "Media3 缓冲时长上限，0 为自动")
    val superChat = Option(SettingsGroup.PLAYER, "superChatType", "SuperChat (醒目留言) 显示类型", 0,
        mapOf(0 to "有效时间内显示", 1 to "常驻显示", 2 to "不显示"), "常驻仅保留本次连接最近 50 条，撤回时立即移除")
    val fullSuper = Flag(SettingsGroup.DANMAKU, "enableFullScreenSC", "全屏显示醒目留言", true)
    val superWidth = NumberField(SettingsGroup.DANMAKU, "fullScreenSCWidth", "全屏醒目留言宽度", 255, 120..600, "dp")
    val superOpacity = ScaleField(SettingsGroup.DANMAKU, "fullScreenSCOpacity", "全屏醒目留言不透明度", 1f, .1f..1f)
    val superScale = ScaleField(SettingsGroup.DANMAKU, "fullScreenSCScale", "全屏醒目留言字号缩放", 1f, .5f..2f)
    val fields = listOf(normal, mobile, stream, cdn, mb, seconds, superChat, fullSuper, superWidth, superOpacity, superScale)
}
