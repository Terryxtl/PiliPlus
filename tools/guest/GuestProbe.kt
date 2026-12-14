package com.example.piliplus.nativeapp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GuestProbe {
    @Test fun guest() {
        val api = Bili()
        fun probe(name: String, load: () -> Any) {
            val result = runCatching(load)
            println(name + " => " + result.fold({ it.toString() }, { it.javaClass.simpleName + " " + it.readable() }))
        }
        probe("detail") { api.detail("BV17x411w7KC").parts.size }
        probe("recommended") { api.feed("推荐",1,0).size }
        probe("popular") { api.feed("热门",1,0).size }
        probe("search") { api.search("Android","video",1,"",0).size }
        probe("stream") { api.stream("BV17x411w7KC",279786,32).quality }
        probe("danmaku") { api.danmaku(279786).size }
        probe("trending") { api.trending().size }
        probe("comments") { api.comments(170001,2,1).size }
        probe("live") { api.feed("直播",1,0).size }
        probe("rank") { api.feed("分区",1,0).size }
        probe("pgc") { api.feed("番剧",1,0).size }
        probe("cinema") { api.feed("影视",1,0).size }
        probe("weekly") { api.weekly().size }
        probe("classics") { api.classics(1).size }
    }
}
