package com.example.piliplus.nativeapp

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val CHANNEL = "offline-transfer"
private const val RUNNING = 7201
private const val RESULT = 7202
internal const val OPEN_DOWNLOADS = "com.example.piliplus.nativeapp.DOWNLOADS"
private const val START = "start"
private const val PAUSE = "pause"
private const val RESUME = "resume"
private const val RETRY = "retry"
private const val OWNER = "owner"

private val Identity.mid get() = when (this) {
    Identity.Checking -> -1L
    is Identity.Guest -> 0L
    is Identity.Signed -> account.profile.mid
}

// Only the selected owner can transfer, and only while an Activity or the dataSync service is running.
// Keep the original guest directory so an upgrade never silently drops the existing queue.
internal class OfflineAccounts(private val app: PiliApp) {
    private val manager = checkNotNull(app.getSystemService(ConnectivityManager::class.java))
    private val queues = mutableMapOf<Long, OfflineQueue>()
    private val identity get() = app.accounts.state.value
    @Volatile private var visible = false
    @Volatile private var service = -1L

    init {
        manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = changed()
        })
        app.writes.launch {
            app.accounts.state.collectLatest { selected ->
                app.getSystemService(NotificationManager::class.java)?.cancel(RESULT)
                // A refresh may replace the Session without emitting a new Identity.
                if (selected is Identity.Signed) snapshotFlow { selected.account.session }.collect { changed() }
                else changed()
            }
        }
    }

    @Synchronized fun current(): OfflineQueue {
        val mid = identity.mid
        return queues.getOrPut(mid) {
            val dir = when (mid) {
                -1L -> "offline-initializing"
                0L -> "offline"
                else -> "offline-$mid"
            }
            OfflineQueue(app.filesDir.resolve(dir), { wifi ->
                if (mid >= 0 && mid == identity.mid && (visible || service == mid)) manager.allowedNetwork(wifi) else null
            }, account = { (identity as? Identity.Signed)?.account?.takeIf { it.profile.mid == mid } },
                selectedOwner = { mid >= 0 && mid == identity.mid })
        }
    }

    @Synchronized private fun changed() = queues.values.forEach { it.changed() }
    fun activity(started: Boolean) { visible = started; changed() }
    fun foreground(owner: Long) { service = owner; changed() }
}

private val OfflineSnapshot.queued get() = items.filter { it.state == OfflineState.QUEUED }

internal fun MainActivity.watchDownloads() {
    val app = application as PiliApp
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            app.downloads.activity(true)
            try {
                app.accounts.state.collectLatest { identity ->
                    if (identity.mid < 0) return@collectLatest
                    app.offline.snapshot.map { it.queued.isNotEmpty() }.distinctUntilChanged().collect { running ->
                        if (running) {
                            try {
                                ContextCompat.startForegroundService(app, Intent(app, OfflineService::class.java)
                                    .setAction(START).putExtra(OWNER, identity.mid))
                            } catch (_: RuntimeException) {
                                app.note("系统暂不允许后台缓存，请保持应用在前台")
                            }
                        }
                    }
                }
            } finally {
                app.downloads.activity(false)
            }
        }
    }
}

class OfflineService : Service() {
    private val app get() = application as PiliApp
    private val notifications get() = checkNotNull(getSystemService(NotificationManager::class.java))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private var queue: OfflineQueue? = null
    private var latestStart = 0
    private val recovery get() = getSharedPreferences("offline-service", MODE_PRIVATE)

    override fun onBind(intent: Intent?) = null

    private fun notification(text: String, mid: Long, action: String? = null, progress: Int = -1): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, RUNNING, Intent(this, MainActivity::class.java)
            .setAction(OPEN_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("离线缓存").setContentText(text).setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET).setOnlyAlertOnce(true)
            .setOngoing(action == PAUSE).setAutoCancel(action != PAUSE)
        if (action == PAUSE) builder.setProgress(100, progress.coerceAtLeast(0), progress < 0)
        if (action != null) {
            val intent = Intent(this, OfflineService::class.java).setAction(action).putExtra(OWNER, mid)
                .setData(android.net.Uri.parse("offline-control://queue/$mid"))
            val control = if (Build.VERSION.SDK_INT >= 26)
                PendingIntent.getForegroundService(this, mid.hashCode(), intent, flags)
            else PendingIntent.getService(this, mid.hashCode(), intent, flags)
            builder.addAction(0, when (action) {
                PAUSE -> "全部暂停"
                RESUME -> "全部继续"
                else -> "重试失败项"
            }, control)
        }
        return builder.build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android advances the start ID even for a stale notification action. Let the
        // current watcher finish against that ID without applying the stale action.
        latestStart = startId
        if (intent != null && watching?.isActive == true &&
            intent.getLongExtra(OWNER, -1) != app.accounts.state.value.mid) return START_STICKY
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "离线缓存", NotificationManager.IMPORTANCE_LOW))
        val starting = notification("正在读取缓存队列", -1)
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(RUNNING, starting, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(RUNNING, starting)
        } catch (_: RuntimeException) {
            app.note("系统暂不允许后台缓存，请保持应用在前台")
            stopSelf(latestStart)
            return START_NOT_STICKY
        }
        watching?.cancel()
        queue = null
        watching = scope.launch {
            val owner = app.accounts.state.first { it.mid >= 0 }
            val mid = owner.mid
            // Never adopt a different account after a sticky restart or failed login.
            val expected = intent?.getLongExtra(OWNER, -1) ?: recovery.getLong(OWNER, -1)
            if (expected != mid) {
                stopSelf(latestStart)
                return@launch
            }
            val tasks = app.offline
            tasks.ready()
            if (owner !== app.accounts.state.value) {
                stopSelf(latestStart)
                return@launch
            }
            queue = tasks
            recovery.edit().putLong(OWNER, mid).apply()
            notifications.cancel(RESULT)
            when (intent?.action) {
                PAUSE -> tasks.pause(tasks.snapshot.value.queued.map { it.key }.toSet())
                RESUME, RETRY -> {
                    val state = if (intent.action == RESUME) OfflineState.PAUSED else OfflineState.FAILED
                    tasks.resume(tasks.snapshot.value.items.filter { it.state == state }.map { it.key }.toSet())
                }
            }
            tasks.flush()
            if (owner !== app.accounts.state.value) {
                stopSelf(latestStart)
                return@launch
            }
            app.downloads.foreground(mid)
            var lastMessage = ""
            combine(tasks.snapshot, app.accounts.state) { state, current -> state to current }
                .first { (state, current) ->
                    if (owner !== current) return@first true
                    val count = state.queued.size
                    if (count == 0) {
                        val failed = state.items.count { it.state == OfflineState.FAILED }
                        val paused = state.items.count { it.state == OfflineState.PAUSED }
                        val done = when {
                            failed > 0 -> notification("$failed 项失败", mid, RETRY)
                            paused > 0 -> notification("$paused 项已暂停", mid, RESUME)
                            state.items.isNotEmpty() -> notification("缓存完成", mid)
                            else -> null
                        }
                        recovery.edit().remove(OWNER).apply()
                        if (done != null && notifications.areNotificationsEnabled()) notifications.notify(RESULT, done)
                        return@first true
                    }
                    val percent = if (state.total > 0) (state.bytes * 100 / state.total).toInt() else -1
                    val status = when {
                        state.active == null && state.queued.any { it.retryAt > System.currentTimeMillis() } -> "等待自动重试"
                        state.active == null -> if (state.wifiOnly) "等待 Wi-Fi" else "等待网络"
                        percent < 0 -> "正在核实授权"
                        else -> "$percent%"
                    }
                    val text = "$count 项待完成 · $status"
                    if (text != lastMessage && notifications.areNotificationsEnabled())
                        notifications.notify(RUNNING, notification(text, mid, PAUSE, percent))
                    lastMessage = text
                    false
                }
            stopSelf(latestStart)
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        watching?.cancel()
        recovery.edit().remove(OWNER).apply()
        app.downloads.foreground(-1)
        queue?.let { it.pause(it.snapshot.value.queued.map { item -> item.key }.toSet()) }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        app.downloads.foreground(-1)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
