package com.example.piliplus.nativeapp

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

/**
 * Tag row under a video's description (upstream video/introduction/ugc `_buildTags`). Tap opens the
 * music page, the topic page or a search; long press copies the shown text. Loads quietly: while
 * loading, on failure or with no tags it shows nothing.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun VideoTagRow(bvid: String, cid: Long, open: Open) {
    val app = LocalApp.current
    val tags by produceState(emptyList<VideoTag>(), bvid, cid) {
        value = try {
            app.api.guest { videoTags(bvid, cid) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }
    if (tags.isEmpty()) return
    val shape = RoundedCornerShape(6.dp)
    FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tags.forEach { tag ->
            val label = videoTagLabel(tag)
            Text(label,
                Modifier.clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .combinedClickable(
                        onLongClickLabel = "复制标签",
                        onLongClick = {
                            app.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("标签", label))
                            app.note("已复制")
                        },
                        onClick = { open(videoTagRoute(tag)) })
                    .padding(horizontal = 11.dp, vertical = 5.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}
