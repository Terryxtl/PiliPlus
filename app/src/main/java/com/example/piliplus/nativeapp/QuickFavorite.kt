package com.example.piliplus.nativeapp

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal val quickFavorite = Flag(SettingsGroup.OTHER, "enableQuickFav", "快速收藏", false,
    "在视频和音频页点按收藏至选定的文件夹，长按选择文件夹。取消收藏前会询问")

// Folder IDs belong to one signed-in user and must never follow an exported preferences file.
internal fun PiliApp.favoriteTarget(active: Active) =
    getSharedPreferences("quick_favorite_" + active.profile.mid, Context.MODE_PRIVATE)

@Composable
internal fun DefaultFolderRow() {
    val app = LocalApp.current
    val active = signedIn()
    key(active) {
        var show by remember { mutableStateOf(false) }
        val prefs = active?.let(app::favoriteTarget)
        var id by remember { mutableLongStateOf(prefs?.getLong("folder", 0) ?: 0) }
        ListItem({ Text("快速收藏文件夹") }, Modifier.clickable(active != null) { show = true },
            supportingContent = {
                Text(when {
                    active == null -> "请先登录"
                    id == 0L -> "尚未选择，点按收藏会打开选择面板"
                    else -> "当前账号 · 文件夹 $id"
                })
            })
        if (show && active != null && prefs != null) {
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            AlertDialog({ if (!busy) show = false }, title = { Text("选择快速收藏文件夹") }, text = {
                Load(active, { app.accounts.scoped(active) { favFolderAll(it) } }) { folders ->
                    LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        if (folders.isEmpty()) item { Text("暂无可用收藏夹") }
                        items(folders, key = { it.id }) { folder ->
                            ListItem({ Text(folder.title) }, Modifier.clickable(!busy) {
                                busy = true
                                scope.launch {
                                    val ok = withContext(Dispatchers.IO) {
                                        prefs.edit().putLong("folder", folder.id).commit()
                                    }
                                    busy = false
                                    if (ok) { id = folder.id; show = false }
                                    else app.note("保存失败，请重试")
                                }
                            }, leadingContent = { RadioButton(folder.id == id, null) },
                                supportingContent = { Text(folder.privacy) })
                        }
                    }
                }
            }, confirmButton = { TextButton({ show = false }, enabled = !busy) { Text("取消") } })
        }
    }
}

@Composable
internal fun QuickFavoriteChip(active: Active, rid: Long, type: Int, label: String, saved: Boolean,
                               choose: () -> Unit, changed: (Boolean) -> Unit) {
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    var busy by remember(active, rid, type) { mutableStateOf(false) }
    var pending by remember(active, rid, type) { mutableStateOf<Set<Long>?>(null) }
    fun change(add: Set<Long>, remove: Set<Long>) {
        app.accounts.scoped(active) { dealFavResources(it, listOf("$rid:$type"), add, remove) }
    }
    LikeChip(label, saved, !busy, click = {
        val target = app.favoriteTarget(active).getLong("folder", 0)
        if (target <= 0) choose()
        else {
            busy = true
            scope.launch {
                try {
                    val folders = withContext(Dispatchers.IO) {
                        app.accounts.scoped(active) { favFolderAll(it, rid, type) }
                    }
                    val memberships = folders.filter { it.favState == 1 }.map { it.id }.toSet()
                    when {
                        memberships.isNotEmpty() -> { changed(true); pending = memberships }
                        folders.none { it.id == target } -> { app.note("已选文件夹不可用，请重新选择"); choose() }
                        else -> {
                            withContext(Dispatchers.IO) { change(setOf(target), emptySet()) }
                            changed(true)
                            app.note("收藏成功")
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { app.note(e.readable() + "，请查看收藏夹确认状态") }
                finally { busy = false }
            }
        }
    }, longClick = choose, longClickLabel = "选择收藏夹")
    pending?.let { ids ->
        ConfirmWrite("取消在线收藏？", "将从已收藏的 ${ids.size} 个文件夹移除。长按收藏可单独调整。",
            "确认移除", { pending = null }, { change(emptySet(), ids) }, {
                pending = null
                changed(false)
                app.note("已取消收藏")
            })
    }
}
