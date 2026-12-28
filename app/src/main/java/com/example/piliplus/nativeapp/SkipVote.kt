package com.example.piliplus.nativeapp

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// Matches lib/http/sponsor_block.dart voteOnSponsorTime. Only the independent
// SponsorBlock identifier is sent, never an account session or a media URL.
internal fun PiliApp.voteSkip(uuid: String, positive: Boolean?, category: SegmentCategory? = null) {
    require((positive == null) != (category == null))
    require(uuid.isNotBlank() && uuid.length <= 128)
    if (!sponsorBlock.enabled || prefs.getBoolean("private", false)) throw IOException("服务未开启")
    val url = "$SPONSOR_BLOCK_SERVER/api/voteOnSponsorTime".toHttpUrl().newBuilder()
        .addQueryParameter("UUID", uuid)
        .apply {
            if (category != null) addQueryParameter("category", category.key)
            else addQueryParameter("type", if (positive == true) "1" else "0")
        }.addQueryParameter("userID", sponsorUserId()).build()
    val request = Request.Builder().url(url).header("origin", "PiliPlus").header("User-Agent", AGENT)
        .post(ByteArray(0).toRequestBody()).build()
    val client = mediaClient.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(15, TimeUnit.SECONDS).build()
    client.newCall(request).execute().use {
        if (it.code != 200) throw IOException(sponsorSubmitError(it.code, ""))
    }
}

@Composable
internal fun SkipVote(segment: SkipSegment) {
    val app = LocalApp.current
    if (segment.uuid.isBlank() || app.prefs.getBoolean("private", false)) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    fun send(positive: Boolean?, category: SegmentCategory? = null) {
        if (busy || done) return
        open = false
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { app.voteSkip(segment.uuid, positive, category) }
                done = true
                app.note("投票成功")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.note(e.readable())
            } finally { busy = false }
        }
    }
    androidx.compose.foundation.layout.Box {
        TextButton({ categories = false; open = true }, enabled = !busy && !done) {
            Text(if (done) "已投票" else if (busy) "提交中…" else "投票")
        }
        DropdownMenu(open, { open = false }) {
            if (!categories) {
                DropdownMenuItem({ Text("赞成票") }, { send(true) })
                DropdownMenuItem({ Text("反对票") }, { send(false) })
                DropdownMenuItem({ Text("更改类别") }, { categories = true })
            } else SegmentCategory.entries.filterNot { it == segment.category }.forEach { type ->
                DropdownMenuItem({ Text(type.title) }, { send(null, type) })
            }
        }
    }
}
