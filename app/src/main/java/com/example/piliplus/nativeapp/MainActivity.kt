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
import androidx.compose.foundation.pager.PagerDefaults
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.*
import java.io.IOException

open class PiliApp : Application(), coil.ImageLoaderFactory {
    override fun newImageLoader() = pictureLoader(prefs.all)
    internal val notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(
        extraBufferCapacity = 1, onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    open val accounts by lazy { Accounts(AccountApi(), EncryptedVault(this)) }

    internal val downloads by lazy { OfflineAccounts(this) }
    internal open val offline: OfflineQueue get() = downloads.current()

    override fun onCreate() {
        super.onCreate()
        if (filesDir.resolve("library.db").exists()) startRecovery() else startServices()
    }

    internal val backupTypeface = mutableStateOf<android.graphics.Typeface?>(null)
    internal var restoreStartup by mutableStateOf(RestoreStartup.READY)
    internal fun startRecovery() {
        restoreStartup = RestoreStartup.CHECKING
        writes.launch {
            val recovered = runCatching { recoverRestore() }.getOrElse {
                restoreStartup = RestoreStartup.RETRY
                return@launch
            }
            if (recovered) note("已回滚上次中断的恢复")
            backupTypeface.value = runCatching {
                library.readSlot(BackupSlot.FONT)?.let { loadBackupFont(it) }
            }.getOrNull()
            startServices()
            restoreStartup = RestoreStartup.READY
        }
    }

    private fun startServices() {
        writes.launch { accounts.restore() }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    open fun createPlayer() = androidx.media3.exoplayer.ExoPlayer.Builder(this)
        .setSeekBackIncrementMs(10000).setSeekForwardIncrementMs(10000).build()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    open fun sourceFor(stream: Stream, item: Entry?) = stream.source(this, item)

    internal open fun nativeReleases() = fetchNativeReleases()
    internal open fun pictureBytes(url: String) = fetchPicture(url)
    internal open val mediaClient by lazy { okhttp3.OkHttpClient() }

    internal open val linkClient get() = shortLinkClient
    open val api by lazy { Bili(PublicGet { GuestNetwork.from(prefs.all) }) }
    open val library by lazy {
        Library(BundledSQLiteDriver().open(filesDir.resolve("library.db").absolutePath))
    }
    val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    @OptIn(ExperimentalCoroutinesApi::class)
    val reports = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @OptIn(ExperimentalCoroutinesApi::class)
    val writes = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    fun note(text: String) {
        android.os.Handler(mainLooper).post {
            if (InterfacePreferences.opacity.read(prefs) < 1f && notices.subscriptionCount.value > 0)
                notices.tryEmit(text)
            else Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        }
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

    private fun destination(intent: Intent) = when (intent.action) {
        OPEN_DOWNLOADS -> "downloads"
        Intent.ACTION_VIEW -> intent.dataString?.let(::incomingRoute)
        else -> null
    }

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
        watchDownloads()
        val initial = if (savedInstanceState == null) destination(intent) else null
        val app = application as PiliApp
        setContent { RestoreGate(app) { App(app, initial, links) } }
    }
}

typealias Open = (String) -> Unit
val LocalApp = staticCompositionLocalOf<PiliApp> { error("No application") }

@Composable
private fun App(app: PiliApp, initial: String?, links: kotlinx.coroutines.channels.ReceiveChannel<String>) {
    val preferences = rememberSettings(app.prefs)
    var stack by rememberSaveable { mutableStateOf<List<String>>(listOfNotNull(initial)) }
    val order = NavigationOrder.indices(preferences)
    var root by rememberSaveable {
        mutableIntStateOf(AppSettings.initial.read(preferences).takeIf { it in order } ?: order.first())
    }
    LaunchedEffect(order) { if (root !in order) root = order.first() }
    val holder = rememberSaveableStateHolder()
    val identity by app.accounts.state.collectAsState()
    val reader = app.reader(identity, Purpose.RECOMMEND)
    val liveAreas = remember(identity, reader) { LiveAreaState() }
    val ranks = remember(identity, reader) { RankSession() }
    // As in bar_set.dart, edits apply next launch, never halfway through a restored pager.
    val homeTabs = rememberSaveable { readHomeTabs(app.prefs).map { it.name } }
    val searches = remember(identity, reader) { mutableMapOf<String, SearchSession>() }
    val screen = stack.lastOrNull()
    val partition = (identity as? Identity.Signed)?.account?.profile?.mid ?: 0L
    fun destinationKey(size: Int, target: String) =
        if (target.startsWith("search") || target.startsWith("shelf:") ||
            target == "downloads" || target.startsWith("cache:")) "$partition/$size:$target"
        else "$size:$target"
    val stateKey = if (screen == null) "root$root" else destinationKey(stack.size, screen)
    fun push(next: String) {
        val top = stack.lastOrNull()
        // A short link is transient. Back should go directly to the page it came from.
        if (top?.startsWith("short:") == true && next != top) {
            holder.removeState(destinationKey(stack.size, top))
            stack = ArrayList(stack.dropLast(1))
        }
        if (next != stack.lastOrNull()) stack = ArrayList(stack + next)
    }
    LaunchedEffect(links) { for (next in links) push(next) }
    val open: Open = { target ->
        // Links with a native page open it; other bilibili.com pages go to the system browser (which keeps the
        // user's sign-in), and pages on other sites open in the in-app browser, which never gets account cookies.
        val outside = if (AppSettings.browser.read(preferences)) {
            val candidate = webAddress(target) ?: target
            (webTarget(candidate) as? WebTarget.Page)?.url?.takeIf { incomingRoute(candidate) == null }
        } else null
        when {
            outside != null -> if (!openOutside(app, outside)) app.note("未找到浏览器")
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
        } else root = order.first()
    }
    BackHandler(stack.isNotEmpty() || (root != order.first() && !AppSettings.directExit.read(preferences)), back)
    CompositionLocalProvider(LocalApp provides app) {
        SettingsTheme(preferences, player = playerDestination(screen)) {
            DisplayModeEffect(AppSettings.frameRate.read(preferences))
            val layout = rememberWindowLayout()
            val tabs = listOf("首页" to Icons.Default.Home, "动态" to Icons.Default.Refresh, "我的" to Icons.Default.Person)
            val hideLabel = AppSettings.labels.read(preferences)
            val feedback = rememberFeedback()
            val selectRoot: (Int) -> Unit = { i -> if (i != root) { feedback(); root = i } }
            val distance = with(LocalDensity.current) { 56.dp.toPx() }
            val mode = AppSettings.collapseMode.read(preferences)
            val bars = if (screen == null && root == 0 && !layout.rail) {
                remember(distance, mode) { HomeBars(distance, mode == 0) }
            } else null
            NativeUpdateNotice(app, preferences)
            NoticeHost(app, preferences)
            Scaffold(bottomBar = {
                if (screen == null && !layout.rail) BottomDestinations(preferences, order, tabs, root,
                    bars.takeIf { AppSettings.collapseBottom.read(preferences) }, selectRoot)
            }) { padding ->
                Row(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    if (screen == null && layout.rail) RailDestinations(open, order, tabs, root, hideLabel,
                        !hideLabel && layout.width != WidthClass.COMPACT && AppSettings.tablet.read(preferences), selectRoot)
                    Box(Modifier.weight(1f).fillMaxHeight().imePadding()
                        .edgeReturn(screen, InterfacePreferences.swipe.read(preferences))
                        .screenMotion(stateKey, stack.size, order.indexOf(root), preferences)
                        .then(if (bars != null) Modifier.nestedScroll(bars) else Modifier)) {
                        holder.SaveableStateProvider(stateKey) {
                            when {
                                screen == null -> when (root) {
                                    0 -> CompositionLocalProvider(LocalHomeBars provides bars) {
                                        Home(open, liveAreas, topBar = !layout.rail, ranks = ranks,
                                            tabs = homeTabs.map(HomeTab::valueOf))
                                    }
                                    1 -> Updates(open)
                                    else -> Mine(open)
                                }
                                screen.startsWith("short:") -> ShortLinkPage(screen, back) {
                                    if (stack.lastOrNull() == screen) push(it)
                                }
                                screen.startsWith("ss:") || screen.startsWith("ep:") || screen.isCourseRoute() -> SeasonPage(screen, open, back)
                                screen.startsWith("live:") -> key(identity) { if (identity !== Identity.Checking) LiveRoom(screen.substringAfter(':').toLong(), open, back) }
                                screen == "search" || screen.startsWith("search:") ->
                                    Search(open, back, searchKeyword(screen).orEmpty(),
                                        session = searches.getOrPut(stateKey) { SearchSession() })
                                screen == "login" -> Login(back)
                                screen == "loginOnly" -> Login(back, addOnly = true)
                                screen == "accounts" -> ManageAccounts(open, back)
                                screen == "messages" -> Messages(open, back)
                                screen == "following" -> Following(open, back)
                                screen == "profile" -> Column { Heading("个人中心", back); Mine(open) }
                                screen == "settings" || screen.startsWith("settings:") ->
                                    Settings(open, back, settingsFocus(screen))
                                screen == "homeTabs" -> HomeTabsEditor(back)
                                screen == "settingsSearch" -> SettingsSearchPage(open, back)
                                screen == "webdav" -> WebDavPage(back)
                                screen.startsWith("dlna:") -> DlnaPage(screen, back)
                                screen == "danmakuBlock" -> DanmakuBlockPage(back)
                                screen == "sponsorBlock" -> SponsorBlockSettings(back)
                                screen == "liveSearch" -> key(identity, reader) { LiveSearchPage(open, back) }
                                screen.startsWith("pgcIndex:") -> PgcIndexPage(screen, open, back)
                                screen.startsWith("pgcReview:") -> PgcReviewPage(screen, open, back)
                                screen.startsWith("dynamic:") || screen.startsWith("topic:") || screen == "topics" -> DynamicPage(screen, open, back)
                                screen.startsWith("article:") || screen.startsWith("readlist:") -> ArticlePage(screen, open, back)
                                screen == "fans" || screen.startsWith("fans:") || screen.startsWith("followings:") || screen.startsWith("followSame:") || screen.startsWith("followed:") -> RelationListPage(screen, open, back)
                                screen == "blacklist" -> BlacklistPage(open, back)
                                screen == "followGroups" -> FollowGroupsPage(open, back)
                                screen == "followTagSort" -> FollowTagSortPage(open, back)
                                screen == "favArticles" -> FavArticlesPage(open, back)
                                screen.startsWith("course-cache:") -> key(identity) { CourseDownloads(screen, open, back) }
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
                                screen.startsWith("cache:") -> key(identity) { CachePlayer(screen, open, back) }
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
    val scope = rememberCoroutineScope()
    SearchDefaultWordEffect()
    val layout = rememberWindowLayout()
    val cell = feedCell(layout)
    val values = LocalAppearance.current
    val bars = LocalHomeBars.current
    val spring = remember(values) { tabSpring(values) }
    val recommendWidth = AppSettings.homeWidth.read(values)
    val names = tabs.map { it.label }
    val pager = rememberPagerState(initialPage = tabs.indexOf(HomeTab.RECOMMEND).coerceAtLeast(0)) { names.size }
    LaunchedEffect(pager.settledPage) { bars?.reveal() }
    Column {
        if (topBar) Row(Modifier.collapse(bars.takeIf { AppSettings.collapseTop.read(values) }, true).padding(start = 14.dp, top = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // On wide windows the pill keeps a phone-like width at the start; the buttons stay at the end.
            val pill = if (layout.rail) Modifier.weight(1f).wrapContentWidth(Alignment.Start)
                .widthIn(max = 560.dp).fillMaxWidth() else Modifier.weight(1f)
            Surface(onClick = { open("search") }, modifier = pill, shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Search, null)
                    // The 搜索默认词 (when enabled in the filter settings) replaces the placeholder.
                    Text(SearchDefaultWord.forReader(purposeReader()).takeUnless { AppSettings.incognito.read(values) }.orEmpty().ifBlank { "搜索视频、番剧、用户" }, Modifier.padding(start = 10.dp),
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
                    else scope.launch { pager.animateScrollToPage(i, animationSpec = spring) }
                }) {
                    Text(name, Modifier.padding(vertical = 12.dp), maxLines = 1)
                }
            }
        }
        // Six short labels spread over a tablet's width read poorly, so wide windows start-align them.
        if (layout.rail) ScrollableTabRow(pager.currentPage, edgePadding = 14.dp, divider = {}, tabs = tabRow)
        else TabRow(pager.currentPage, divider = {}, tabs = tabRow)
        val pagerModifier = Modifier.weight(1f)
        HomePagerThreshold { system ->
            HorizontalPager(pager, pagerModifier, flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = spring)) { section ->
                CompositionLocalProvider(LocalViewConfiguration provides system) {
                    HomeSection(tabs[section], open, liveAreas, ranks, cell, recommendWidth)
                }
            }
        }
    }
}

@Composable
private fun HomeSection(tab: HomeTab, open: Open, liveAreas: LiveAreaState, ranks: RankSession,
                        cell: androidx.compose.ui.unit.Dp, recommendWidth: Int) {
    Column(Modifier.fillMaxSize()) {
        val label = tab.label
        when (tab) {
            HomeTab.LIVE -> LiveHome(open, liveAreas)
            HomeTab.ANIME, HomeTab.CINEMA -> {
                TextButton({ open(if (tab == HomeTab.ANIME) "pgcIndex:1" else "pgcIndex:102") },
                    Modifier.align(Alignment.End).padding(end = 8.dp)) { Text("索引") }
                if (tab == HomeTab.ANIME && AppSettings.calendar.read(LocalAppearance.current)) AnimeCalendar(open)
                val reader = purposeReader()
                Feed(label to reader, open, cell = cell) { page -> reader.read { feed(label, page, 0) } }
            }
            HomeTab.HOT -> Hot(open)
            HomeTab.RECOMMEND -> Recommendations(open, if (recommendWidth == 0) cell else recommendWidth.dp)
            HomeTab.RANK -> Rankings(open, ranks)
        }
    }
}

@Composable
private fun Hot(open: Open) {
    val app = LocalApp.current
    val owner = LocalApp.current.accounts.state.collectAsState().value.forUse(Purpose.RECOMMEND)
    val reader = purposeReader()
    val cell = feedCell(rememberWindowLayout())
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val popular = AppSettings.popular.read(LocalAppearance.current)
    if (popular) Choices(listOf("综合热门", "每周必看", "入站必刷"), tab) { tab = it }
    when (if (popular) tab else 0) {
        0 -> Feed("popular" to owner, open, cell = cell) { page ->
            reader.read {
                rankedVideos(api("/x/web-interface/popular", "pn" to page, "ps" to 20).obj("data").list("list"),
                    RcmdRules.read(app.prefs, app.feedbackPrefs(owner)))
            }
        }
        1 -> Load("weekly" to reader, { reader.read { weekly() } }) { weeks ->
            var index by rememberSaveable { mutableIntStateOf(0) }
            val current = weeks.getOrNull(index)
            if (current == null) Text("暂无周榜", Modifier.padding(16.dp))
            else {
                LazyRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(weeks.size) { i -> FilterChip(index == i, { index = i }, { Text("第${weeks[i].first}期") }) }
                }
                Text(current.second, Modifier.padding(horizontal = 14.dp), style = MaterialTheme.typography.bodySmall)
                Feed(current.first, open, false, cell) { reader.read { weeklyVideos(current.first) } }
            }
        }
        else -> Feed("classics" to reader, open, cell = cell) { page -> reader.read { classics(page) } }
    }
}
