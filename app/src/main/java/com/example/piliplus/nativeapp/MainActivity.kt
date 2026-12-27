package com.example.piliplus.nativeapp

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.*
import java.io.IOException

open class PiliApp : Application() {
    open val accounts by lazy { Accounts(AccountApi(), EncryptedVault(this)) }

    internal open val offline by lazy {
        val manager = getSystemService(android.net.ConnectivityManager::class.java)!!
        OfflineQueue(filesDir.resolve("offline"), manager::allowedNetwork).apply { watch(manager) }
    }

    override fun onCreate() {
        super.onCreate()
        writes.launch { accounts.restore() }
        writes.launch { offline.changed() }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    open fun createPlayer() = androidx.media3.exoplayer.ExoPlayer.Builder(this)
        .setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    open fun sourceFor(stream: Stream, item: Entry?) = stream.source(this, item)

    internal open val mediaClient by lazy { okhttp3.OkHttpClient() }

    internal open val linkClient get() = shortLinkClient
    open val api by lazy { Bili() }
    open val library by lazy {
        Library(BundledSQLiteDriver().open(filesDir.resolve("library.db").absolutePath))
    }
    val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    @OptIn(ExperimentalCoroutinesApi::class)
    val reports = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @OptIn(ExperimentalCoroutinesApi::class)
    val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    fun note(text: String) {
        android.os.Handler(mainLooper).post { Toast.makeText(this, text, Toast.LENGTH_SHORT).show() }
    }
    fun external(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme != "https" || uri.host?.endsWith(".bilibili.com") != true) return
        try {
            val view = Intent(Intent.ACTION_VIEW, uri)
            val target = if (incomingRoute(url) == null) view else Intent.createChooser(view, "在浏览器打开")
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(this, MainActivity::class.java)))
            startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) { note("未找到浏览器") }
    }
}

class MainActivity : ComponentActivity() {
    var inPip by mutableStateOf(false)
        private set

    private val links = kotlinx.coroutines.channels.Channel<String>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun destination(intent: Intent) =
        intent.takeIf { it.action == Intent.ACTION_VIEW }?.dataString?.let(::incomingRoute)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A warm link is a one-shot navigation event. Leave the launch intent intact.
        destination(intent)?.let { links.trySend(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        inPip = isInPictureInPictureMode
        addOnPictureInPictureModeChangedListener { inPip = it.isInPictureInPictureMode }
        enableEdgeToEdge()
        val initial = if (savedInstanceState == null) destination(intent) else null
        setContent { App(application as PiliApp, initial, links) }
    }
}

typealias Open = (String) -> Unit
val LocalApp = staticCompositionLocalOf<PiliApp> { error("No application") }

@Composable
private fun App(app: PiliApp, initial: String?, links: kotlinx.coroutines.channels.ReceiveChannel<String>) {
    var mode by remember { mutableIntStateOf(app.prefs.getInt("theme", 0)) }
    val dark = when (mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val colors = if (dark) darkColorScheme(primary = Color(0xff80d89e), secondaryContainer = Color(0xff225039),
        surface = Color(0xff101512), background = Color(0xff101512), surfaceContainer = Color(0xff1c261f))
    else lightColorScheme(primary = Color(0xff006d40), secondaryContainer = Color(0xffceead6),
        surface = Color(0xfff8fbf6), background = Color(0xfff8fbf6), surfaceContainer = Color(0xffe7f1e9),
        surfaceVariant = Color(0xffe5eee6), onSurfaceVariant = Color(0xff526057))
    var stack by rememberSaveable { mutableStateOf<List<String>>(listOfNotNull(initial)) }
    var root by rememberSaveable { mutableIntStateOf(0) }
    val holder = rememberSaveableStateHolder()
    // Keep public room pages above the destination switch, out of the saved-state Bundle.
    val liveAreas = remember { LiveAreaState() }
    val ranks = remember { RankSession() }
    // As in bar_set.dart, edits apply next launch, never halfway through a restored pager.
    val homeTabs = rememberSaveable { readHomeTabs(app.prefs).map { it.name } }
    val searches = remember { mutableMapOf<String, SearchSession>() }
    val screen = stack.lastOrNull()
    val stateKey = if (screen == null) "root$root" else "${stack.size}:$screen"
    fun push(next: String) {
        val top = stack.lastOrNull()
        // A short link is transient. Back should go directly to the page it came from.
        if (top?.startsWith("short:") == true && next != top) {
            holder.removeState("${stack.size}:$top")
            stack = ArrayList(stack.dropLast(1))
        }
        if (next != stack.lastOrNull()) stack = ArrayList(stack + next)
    }
    LaunchedEffect(links) { for (next in links) push(next) }
    val open: Open = { target ->
        // Links with a native page open it; other bilibili.com pages go to the system browser (which keeps the
        // user's sign-in), and pages on other sites open in the in-app browser, which never gets account cookies.
        when {
            target.startsWith("https:") || target.startsWith("http:") || target.startsWith("bilibili:") -> {
                val native = incomingRoute(target)
                val host = Uri.parse(target).host
                if (native != null) push(native)
                else if (host == "bilibili.com" || host?.endsWith(".bilibili.com") == true) app.external(target.https())
                else if (target.https().isNotEmpty()) push(webRouteFor(target.https()))
            }
            target.startsWith("av", ignoreCase = true) -> externalVideoId(target)?.let(::push)
            else -> push(target)
        }
    }
    val back = {
        if (stack.isNotEmpty()) {
            stack = ArrayList(stack.dropLast(1))
            searches.remove(stateKey)
            holder.removeState(stateKey)
        } else root = 0
    }
    BackHandler(stack.isNotEmpty() || root != 0, back)
    CompositionLocalProvider(LocalApp provides app) {
        MaterialTheme(colorScheme = colors) {
            val layout = rememberWindowLayout()
            val tabs = listOf("首页" to Icons.Default.Home, "动态" to Icons.Default.Refresh, "我的" to Icons.Default.Person)
            Scaffold(bottomBar = {
                if (screen == null && !layout.rail) NavigationBar {
                    tabs.forEachIndexed { i, (name, icon) ->
                        NavigationBarItem(selected = root == i, onClick = { root = i },
                            icon = { Icon(icon, null) }, label = { Text(name) })
                    }
                }
            }) { padding ->
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    // Wide windows keep the top-level destinations in a rail beside the content.
                    if (screen == null && layout.rail) NavigationRail(header = { RailHeader(open) }) {
                        Spacer(Modifier.weight(1f))
                        tabs.forEachIndexed { i, (name, icon) ->
                            NavigationRailItem(selected = root == i, onClick = { root = i },
                                icon = { Icon(icon, null) }, label = { Text(name) })
                        }
                        Spacer(Modifier.weight(1f))
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().imePadding()) {
                        holder.SaveableStateProvider(stateKey) {
                            when {
                                screen == null -> when (root) {
                                    0 -> Home(open, liveAreas, topBar = !layout.rail, ranks = ranks,
                                        tabs = homeTabs.map(HomeTab::valueOf))
                                    1 -> Updates(open)
                                    else -> Mine(open)
                                }
                                screen.startsWith("short:") -> ShortLinkPage(screen, back) {
                                    if (stack.lastOrNull() == screen) push(it)
                                }
                                screen.startsWith("ss:") || screen.startsWith("ep:") -> SeasonPage(screen, open, back)
                                screen.startsWith("live:") -> LiveRoom(screen.substringAfter(':').toLong(), open, back)
                                screen == "search" || screen.startsWith("search:") ->
                                    Search(open, back, searchKeyword(screen).orEmpty(),
                                        session = searches.getOrPut(stateKey) { SearchSession() })
                                screen == "login" -> Login(back)
                                screen == "accounts" -> ManageAccounts(open, back)
                                screen == "messages" -> Messages(open, back)
                                screen == "following" -> Following(open, back)
                                screen == "profile" -> Column { Heading("个人中心", back); Mine(open) }
                                screen == "settings" || screen.startsWith("settings:") -> Settings(mode, {
                                    mode = it
                                    app.prefs.edit().putInt("theme", it).apply()
                                }, back, blockRules = { open("danmakuBlock") }, sponsorBlock = { open("sponsorBlock") },
                                    webDav = { open("webdav") }, focus = settingsFocus(screen), search = { open("settingsSearch") },
                                    feedFilters = { open("feedSettings") }, homeTabs = { open("homeTabs") })
                                screen == "homeTabs" -> HomeTabsEditor(back)
                                screen == "settingsSearch" -> SettingsSearchPage(open, back)
                                screen == "webdav" -> WebDavPage(back)
                                screen.startsWith("dlna:") -> DlnaPage(screen, back)
                                screen == "danmakuBlock" -> DanmakuBlockPage(back)
                                screen == "sponsorBlock" -> SponsorBlockSettings(back)
                                screen == "liveSearch" -> LiveSearchPage(open, back)
                                screen.startsWith("pgcIndex:") -> PgcIndexPage(screen, open, back)
                                screen.startsWith("pgcReview:") -> PgcReviewPage(screen, open, back)
                                screen.startsWith("dynamic:") || screen.startsWith("topic:") || screen == "topics" -> DynamicPage(screen, open, back)
                                screen.startsWith("article:") || screen.startsWith("readlist:") -> ArticlePage(screen, open, back)
                                screen == "fans" || screen.startsWith("fans:") || screen.startsWith("followings:") || screen.startsWith("followSame:") || screen.startsWith("followed:") -> RelationListPage(screen, open, back)
                                screen == "blacklist" -> BlacklistPage(open, back)
                                screen == "followGroups" -> FollowGroupsPage(open, back)
                                screen == "followTagSort" -> FollowTagSortPage(open, back)
                                screen == "favArticles" -> FavArticlesPage(open, back)
                                screen == "favCheese" -> FavCoursesPage(open, back)
                                screen == "favNotes" -> FavNotesPage(open, back)
                                screen == "favTopics" -> FavTopicsPage(open, back)
                                screen == "favFolderSort" -> FavFolderSortPage(open, back)
                                screen.startsWith("favSort:") -> FavSortPage(screen, open, back)
                                screen == "loginDevices" -> LoginDevicesPage(open, back)
                                screen == "accountLogs" || screen.startsWith("accountLogs:") -> AccountLogsPage(screen, open, back)
                                screen == "myReplies" -> MyRepliesPage(open, back)
                                screen == "subscriptions" -> SubscriptionsPage(open, back)
                                screen.startsWith("subscription:") -> SubscriptionDetailPage(screen, open, back)
                                screen == "fansMedals" -> FansMedalsPage(open, back)
                                screen == "spaceSettings" -> SpaceSettingsPage(open, back)
                                screen == "whisperSettings" -> WhisperSettingsPage(open, back)
                                screen.startsWith("whisperLinkSettings:") -> WhisperLinkSettingsPage(screen, open, back)
                                screen.startsWith("whisperFolded:") -> WhisperFoldedPage(screen, open, back)
                                screen.startsWith("spaceExtra:") || screen.startsWith("spaceSeason:") || screen.startsWith("spaceSeries:") -> SpaceExtraPage(screen, open, back)
                                screen.startsWith("liveDmBlock:") -> LiveDmBlockPage(screen, open, back)
                                screen == "dynamicCreate" || screen.startsWith("dynamicCreate:") || screen.startsWith("dynamicRepost:") ->
                                    DynamicCreatePage(screen, open, back) { insert -> EmotePanel(insert) }
                                screen.startsWith("account:") -> OnlineShelf(Shelf.valueOf(screen.substringAfter(':')), open, back)
                                screen.startsWith("shelf:") -> ShelfPage(Shelf.valueOf(screen.substringAfter(':')), open, back)
                                screen == "editProfile" -> EditProfilePage(open, back)
                                screen == "feedSettings" -> FeedSettingsPage(open, back)
                                screen.startsWith("favDetail:") || screen.startsWith("favSearch:") -> FavFolderPage(screen, open, back)
                                screen == "followSearch" || screen.startsWith("followSearch:") -> FollowSearchPage(screen, open, back)
                                screen.startsWith("user:") -> Member(screen.substringAfter(':'), open, back)
                                screen == "downloads" -> ShelfPage(Shelf.LOCAL, open, back, startQueue = true)
                                screen.startsWith("cache:") -> LocalPlayer(screen, back)
                                screen.startsWith("content:") -> LocalPlayer(screen, back)
                                screen.startsWith("audio:") -> AudioPage(screen, open, back)
                                screen.startsWith("music:") -> MusicPage(screen, open, back)
                                screen.startsWith("replySearch:") -> ReplySearchPage(screen, open, back)
                                screen.startsWith("match:") -> MatchInfoPage(screen, open, back)
                                screen.startsWith("web:") -> WebPage(screen, open, back)
                                screen.startsWith("share:") -> ContactPage(screen, open, back)
                                screen.startsWith("save:") -> SavePanelPage(screen, open, back)
                                screen.startsWith("bubble:") -> BubblePage(screen, open, back)
                                else -> Video(screen, open, back)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Heading(title: String, back: (() -> Unit)? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
        Text(title, Modifier.weight(1f).padding(start = 10.dp), style = MaterialTheme.typography.titleLarge)
        action()
    }
}

@Composable
fun Choices(options: List<String>, selected: Int, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { i, value ->
            FilterChip(i == selected, { select(i) }, { Text(value) }, shape = CircleShape)
        }
    }
}

fun Throwable.readable() = when (this) {
    is Expired -> "登录状态已失效，请重新登录"
    is AccountFailure -> message ?: "账号请求失败"
    is IOException -> message?.takeIf { it.startsWith("接口") || it.startsWith("服务") } ?: "网络连接失败，请检查网络"
    else -> "数据格式异常，暂时无法显示"
}

@Composable
fun Failure(message: String, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        TextButton(retry) { Text("重试") }
    }
}

@Composable
fun <T : Any> Load(id: Any, fetch: suspend () -> T, content: @Composable (T) -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    key(id, attempt) {
        var result by remember { mutableStateOf<Result<T>?>(null) }
        LaunchedEffect(Unit) {
            // Keep the return from IO on Android's main looper even when a test
            // composition uses an unconfined frame clock. Playback builds its player here.
            withContext(Dispatchers.Main.immediate) {
                result = withContext(Dispatchers.IO) { runCatching { fetch() } }
            }
        }
        val response = result
        when {
            response == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            response.isFailure -> Failure(response.exceptionOrNull()!!.readable()) { attempt++ }
            else -> content(response.getOrThrow())
        }
    }
}

/**
 * Home tabs. [topBar] shows the search pill, message and profile buttons; a wide window whose
 * navigation rail carries [RailHeader] passes false, as upstream hides the bar beside its side bar.
 */
@Composable
internal fun Home(open: Open, liveAreas: LiveAreaState, topBar: Boolean = true,
                  ranks: RankSession = remember { RankSession() }, tabs: List<HomeTab> = HomeTab.entries) {
    val app = LocalApp.current
    val api = app.api
    val scope = rememberCoroutineScope()
    SearchDefaultWordEffect()
    val layout = rememberWindowLayout()
    val cell = feedCell(layout)
    val names = tabs.map { it.label }
    val pager = rememberPagerState(initialPage = tabs.indexOf(HomeTab.RECOMMEND).coerceAtLeast(0)) { names.size }
    Column {
        if (topBar) Row(Modifier.padding(start = 14.dp, top = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // On wide windows the pill keeps a phone-like width at the start; the buttons stay at the end.
            val pill = if (layout.rail) Modifier.weight(1f).wrapContentWidth(Alignment.Start)
                .widthIn(max = 560.dp).fillMaxWidth() else Modifier.weight(1f)
            Surface(onClick = { open("search") }, modifier = pill, shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null)
                    // The 搜索默认词 (when enabled in the filter settings) replaces the placeholder.
                    Text(SearchDefaultWord.value.ifBlank { "搜索视频、番剧、用户" }, Modifier.padding(start = 10.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            HomeMailButton(open)
            IconButton({ open("profile") }) { Icon(Icons.Default.AccountCircle, "个人中心") }
        }
        val tabRow: @Composable () -> Unit = {
            names.forEachIndexed { i, name ->
                Tab(i == pager.currentPage, {
                    if (i == pager.settledPage && tabs[i] == HomeTab.RANK) ranks.reselect?.invoke()
                    else scope.launch { pager.animateScrollToPage(i) }
                }) {
                    Text(name, Modifier.padding(vertical = 12.dp), maxLines = 1)
                }
            }
        }
        // Six short labels spread over a tablet's width read poorly, so wide windows start-align them.
        if (layout.rail) ScrollableTabRow(pager.currentPage, edgePadding = 14.dp, divider = {}, tabs = tabRow)
        else TabRow(pager.currentPage, divider = {}, tabs = tabRow)
        HorizontalPager(pager, Modifier.weight(1f)) { section ->
            Column(Modifier.fillMaxSize()) {
                val label = names[section]
                when (tabs[section]) {
                    HomeTab.LIVE -> LiveHome(open, liveAreas)
                    HomeTab.ANIME, HomeTab.CINEMA -> {
                        TextButton({ open(if (tabs[section] == HomeTab.ANIME) "pgcIndex:1" else "pgcIndex:102") },
                            Modifier.align(Alignment.End).padding(end = 8.dp)) { Text("索引") }
                        Feed(label, open, cell = cell) { page -> api.guest { feed(label, page, 0) } }
                    }
                    HomeTab.HOT -> Hot(open)
                    HomeTab.RECOMMEND -> Recommendations(open, cell)
                    HomeTab.RANK -> Rankings(open, ranks)
                }
            }
        }
    }
}

@Composable
private fun Hot(open: Open) {
    val app = LocalApp.current
    val api = app.api
    val cell = feedCell(rememberWindowLayout())
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Choices(listOf("综合热门", "每周必看", "入站必刷"), tab) { tab = it }
    when (tab) {
        0 -> Feed("popular", open, cell = cell) { page ->
            api.guest {
                rankedVideos(api("/x/web-interface/popular", "pn" to page, "ps" to 20).obj("data").list("list"),
                    RcmdRules.read(app.prefs))
            }
        }
        1 -> Load("weekly", { api.weekly() }) { weeks ->
            var index by rememberSaveable { mutableIntStateOf(0) }
            val current = weeks.getOrNull(index)
            if (current == null) Text("暂无周榜", Modifier.padding(16.dp))
            else {
                LazyRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(weeks.size) { i -> FilterChip(index == i, { index = i }, { Text("第${weeks[i].first}期") }) }
                }
                Text(current.second, Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                Feed(current.first, open, false, cell) { api.weeklyVideos(current.first) }
            }
        }
        else -> Feed("classics", open, cell = cell) { api.classics(it) }
    }
}
