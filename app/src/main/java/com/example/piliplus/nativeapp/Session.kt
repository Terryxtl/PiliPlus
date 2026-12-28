package com.example.piliplus.nativeapp

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// Deliberately not a data class. Never put this in saved state, an Intent or a log.
class Session(val mid: Long, private val sess: String, val csrf: String, private val checksum: String = "",
              internal val accessKey: String = "", private val expires: Long = 0, internal val refresh: String = "") {
    init {
        require(mid > 0 && sess.length in 1..4096 && csrf.length in 1..128)
        require(checksum.length <= 128 && accessKey.length <= 512 && refresh.length <= 1024 && expires >= 0)
        require(listOf(sess, csrf, checksum, accessKey, refresh).all { token ->
            token.all { it.code in 33..126 && it !in ";,\"\\" }
        })
    }

    fun cookie() = "SESSDATA=$sess; bili_jct=$csrf; DedeUserID=$mid" +
        (if (checksum.isNotBlank()) "; DedeUserID__ckMd5=$checksum" else "")

    internal fun canUseApp(now: Long = System.currentTimeMillis() / 1000) =
        accessKey.isNotEmpty() && expires > now

    internal fun webOnly() = Session(mid, sess, csrf, checksum)

    fun encode() = JSONObject().put("id", mid).put("s", sess).put("c", csrf).put("m", checksum)
        .put("access", accessKey).put("until", expires).put("refresh", refresh)
        .toString().toByteArray()

    companion object {
        fun decode(bytes: ByteArray): Session {
            val fields = JSONObject(String(bytes))
            return Session(fields.getLong("id"), fields.getString("s"), fields.getString("c"), fields.optString("m"),
                fields.optString("access"), fields.optLong("until"), fields.optString("refresh"))
        }
    }
}

data class Roster(val selected: Long? = null, val ids: List<Long> = emptyList())

interface Vault {
    fun roster(): Roster
    fun read(mid: Long): Session
    fun read(): Session? = roster().selected?.let { read(it) }
    fun save(session: Session)
    fun select(mid: Long)
    fun remove(mid: Long)
    fun clear()
}

enum class Purpose(val label: String) {
    HISTORY("记录观看"), RECOMMEND("推荐"), VIDEO("视频取流")
}

// Missing settings follow the main account for history and recommendations.
// A zero is always anonymous. Existing installs keep guest playback until explicitly changed.
interface PurposeVault : Vault {
    fun assignments(main: Long): Map<Purpose, Long>
    fun assign(main: Long, purpose: Purpose, target: Long)
    fun replace(session: Session)
}

private const val ALIAS = "piliplus.session.v1"

private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun deviceKey(alias: String): SecretKey {
    val existing = keyStore().getKey(alias, null) as? SecretKey
    if (existing != null) return existing
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setRandomizedEncryptionRequired(true)
        .build())
    return generator.generateKey()
}

// One atomic commit for the selector and sealed slots. Only the selected slot is opened.
// The outer key, file and AAD also read the original single-session format.
class EncryptedVault(
    file: File,
    private val key: (String) -> SecretKey,
    private val destroy: (String) -> Unit
) : PurposeVault {
    constructor(context: Context) : this(context.noBackupFilesDir.resolve("session.v1"), ::deviceKey,
        { keyStore().deleteEntry(it) })

    private val storage = AtomicFile(file)

    private fun seal(alias: String, bytes: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(alias))
        cipher.updateAAD(alias.toByteArray())
        require(cipher.iv.size == 12)
        return cipher.iv + cipher.doFinal(bytes)
    }

    private fun open(alias: String, bytes: ByteArray): ByteArray {
        require(bytes.size in 29..MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(alias.toByteArray())
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    private fun load(): JSONObject {
        val bytes = try { storage.readFully() } catch (_: FileNotFoundException) {
            return JSONObject().put("slots", JSONObject())
        }
        val plain = open(ALIAS, bytes)
        val doc = JSONObject(String(plain))
        if (doc.has("slots")) return doc
        val old = Session.decode(plain)
        val migrated = JSONObject().put("slots", JSONObject())
        put(migrated, old)
        return migrated
    }

    private fun commit(doc: JSONObject) {
        val bytes = seal(ALIAS, doc.toString().toByteArray())
        require(bytes.size <= MAX_BYTES)
        val out = storage.startWrite()
        try {
            out.write(bytes)
            out.fd.sync()
            storage.finishWrite(out)
        } catch (e: Exception) {
            storage.failWrite(out)
            throw e
        }
        check(storage.readFully().contentEquals(bytes))
    }

    override fun roster(): Roster {
        val doc = load()
        val ids = doc.getJSONObject("slots").keys().asSequence().map { it.toLong() }.sorted().toList()
        val selected = doc.optLong("selected").takeIf { it > 0 }
        require(selected == null || selected in ids)
        return Roster(selected, ids)
    }

    override fun read(mid: Long): Session {
        val slot = load().getJSONObject("slots").getJSONObject(mid.toString())
        val bytes = Base64.decode(slot.getString("sealed"), Base64.NO_WRAP)
        return Session.decode(open(slot.getString("alias"), bytes)).also { require(it.mid == mid) }
    }

    private fun put(doc: JSONObject, session: Session, select: Boolean = true) {
        val slots = doc.getJSONObject("slots")
        val id = session.mid.toString()
        val previous = slots.optJSONObject(id)?.getString("alias")
        val alias = previous ?: "piliplus.slot." + UUID.randomUUID()
        try {
            val data = Base64.encodeToString(seal(alias, session.encode()), Base64.NO_WRAP)
            slots.put(id, JSONObject().put("alias", alias).put("sealed", data))
            commit(if (select) doc.put("selected", session.mid) else doc)
        } catch (e: Exception) {
            if (previous == null) runCatching { destroy(alias) }
            throw e
        }
    }

    override fun save(session: Session) = put(load(), session)

    override fun replace(session: Session) {
        val doc = load()
        require(doc.getJSONObject("slots").has(session.mid.toString()))
        put(doc, session, select = false)
    }

    override fun assignments(main: Long): Map<Purpose, Long> {
        val values = load().obj("uses").obj(main.toString())
        return Purpose.entries.filter { values.has(it.name) }.associateWith { values.getLong(it.name) }
    }

    override fun assign(main: Long, purpose: Purpose, target: Long) {
        val doc = load()
        require(doc.optLong("selected") == main && (target == 0L || doc.obj("slots").has(target.toString())))
        val uses = doc.obj("uses")
        val settings = uses.obj(main.toString()).put(purpose.name, target)
        commit(doc.put("uses", uses.put(main.toString(), settings)))
    }

    override fun select(mid: Long) {
        val doc = load()
        require(doc.getJSONObject("slots").has(mid.toString()))
        commit(doc.put("selected", mid))
    }

    override fun remove(mid: Long) {
        val doc = load()
        val slots = doc.getJSONObject("slots")
        val slot = slots.remove(mid.toString()) as? JSONObject ?: return
        if (doc.optLong("selected") == mid) doc.remove("selected")
        val uses = doc.obj("uses")
        uses.remove(mid.toString())
        uses.keys().forEach { key ->
            val settings = uses.getJSONObject(key)
            Purpose.entries.filter { settings.optLong(it.name) == mid }.forEach { settings.put(it.name, 0L) }
        }
        if (slots.length() == 0) erase() else commit(doc)
        destroy(slot.getString("alias"))
    }

    private fun erase() {
        storage.delete()
        destroy(ALIAS)
        check(!storage.baseFile.exists())
    }

    override fun clear() {
        val slots = runCatching { load().getJSONObject("slots") }.getOrDefault(JSONObject())
        erase()
        slots.keys().forEach { destroy(slots.getJSONObject(it).getString("alias")) }
    }

    private companion object { const val MAX_BYTES = 1024 * 1024 }
}

open class AccountFailure(message: String) : IOException(message)
internal class GrantRejected : AccountFailure("App 授权已失效，请重新登录")
class Expired : IOException()
class Profile(val mid: Long, val name: String, val face: String, internal val webKey: String = "")
class Active(val profile: Profile, session: Session, private val uses: Map<Purpose, Active?> = emptyMap()) {
    internal var session by androidx.compose.runtime.mutableStateOf(session)
        private set
    internal fun update(grant: Session) {
        require(grant.mid == profile.mid)
        session = grant
    }

    internal fun forUse(purpose: Purpose): Active? =
        if (uses.containsKey(purpose)) uses[purpose]?.let { if (it.profile.mid == profile.mid) this else it }
        else if (purpose == Purpose.VIDEO) null else this

    internal fun revokeConsent() {
        setReporting(false)
        personalize(false)
        uses.values.filterNotNull().distinct().forEach { it.revokeConsent() }
    }

    private fun rebind(settings: Map<Purpose, Active?>) = Active(profile, session,
        settings.mapValues { (_, value) -> value?.let { Active(it.profile, it.session) } })

    internal fun withAssignment(purpose: Purpose, target: Active?) = rebind(uses + (purpose to target))

    internal fun without(mid: Long) =
        rebind(uses.mapValues { (_, value) -> value?.takeUnless { it.profile.mid == mid } })

    // A fresh login or process restart always requires a new opt-in.
    private val reporting = MutableStateFlow(false)
    val reportHistory: StateFlow<Boolean> = reporting
    private var consent: Any? = null

    // Switching off invalidates even queued work that wakes up after a new opt-in.
    @Synchronized internal fun setReporting(enabled: Boolean) {
        consent = if (enabled) Any() else null
        reporting.value = enabled
    }

    @Synchronized internal fun reportConsent() = consent

    @Synchronized internal fun stopReporting(expected: Any): Boolean {
        if (consent !== expected) return false
        setReporting(false)
        return true
    }
    private val personalized = androidx.compose.runtime.mutableStateOf(false)
    internal val recommendations: androidx.compose.runtime.State<Boolean> = personalized
    internal fun personalize(enabled: Boolean) { personalized.value = enabled }
    internal val unread = Unread()
}

sealed interface Identity {
    data object Checking : Identity
    class Guest(val reason: String = "", val retry: Boolean = false) : Identity
    class Signed(val account: Active) : Identity
}

class Accounts(val api: AccountApi, private val vault: Vault) {
    private val current = MutableStateFlow<Identity>(Identity.Checking)
    val state: StateFlow<Identity> = current
    private val stored = MutableStateFlow(Roster())
    val roster: StateFlow<Roster> = stored
    private var generation = 0L
    private val requests = mutableSetOf<okhttp3.Call>()

    @Synchronized
    fun ticket() = ++generation

    @Synchronized
    fun cancel(token: Long) {
        if (token == generation) generation++
    }

    private fun change(identity: Identity) {
        generation++
        (current.value as? Identity.Signed)?.account?.revokeConsent()
        current.value = identity
        requests.forEach { it.cancel() }
        requests.clear()
    }

    private fun forget(mid: Long, reason: String) {
        val selected = stored.value.selected == mid
        if (selected) change(Identity.Guest(reason))
        else (current.value as? Identity.Signed)?.account?.let { main ->
            if (Purpose.entries.any { main.forUse(it)?.profile?.mid == mid })
                change(Identity.Signed(main.without(mid)))
        }
        try {
            vault.remove(mid)
            stored.value = vault.roster()
        } catch (_: Exception) {
            if (selected) current.value = Identity.Guest("未能彻底清除本机登录信息，请重试", retry = true)
            throw AccountFailure("未能彻底清除本机登录信息")
        }
    }

    fun restore() {
        val token = synchronized(this) {
            if (current.value is Identity.Signed) return
            current.value = Identity.Checking
            ticket()
        }
        try {
            val session = synchronized(this) {
                if (token != generation) return
                stored.value = vault.roster()
                vault.read() ?: run { change(Identity.Guest()); return }
            }
            verify(token, session, persist = false)
        } catch (e: Exception) {
            synchronized(this) {
                if (token != generation) return
                if (e is Expired) {
                    stored.value.selected?.let { runCatching { forget(it, "登录已过期，请重新登录") } }
                } else change(Identity.Guest("暂时无法验证账号，正在使用游客模式", retry = true))
            }
        }
    }

    fun verify(token: Long, session: Session, persist: Boolean = true,
               started: (okhttp3.Call) -> Unit = {}): Boolean {
        synchronized(this) { if (token != generation) return false }
        val gateway = api.observing(started)
        // A stored App grant may still be renewable when the Web cookie no longer works.
        // Never refresh an unverified import. A transient failure keeps the stored slot for retry.
        var effective = session
        val profile = try {
            gateway.profile(session)
        } catch (expired: Expired) {
            if (persist || session.refresh.isEmpty()) throw expired
            synchronized(this) { if (token != generation) return false }
            effective = try { gateway.refreshGrant(session) } catch (_: GrantRejected) { throw expired }
            gateway.profile(effective)
        }
        if (session.mid != profile.mid) throw Expired()
        val settings = synchronized(this) {
            if (generation != token) return false
            (vault as? PurposeVault)?.assignments(session.mid).orEmpty()
        }
        val loaded = mutableMapOf<Long, Active?>()
        val uses = mutableMapOf<Purpose, Active?>()
        for ((purpose, mid) in settings) {
            if (mid == session.mid && purpose != Purpose.VIDEO) continue
            if (mid !in loaded) loaded[mid] = when (mid) {
                0L -> null
                session.mid -> Active(profile, effective)
                else -> try {
                    val target = synchronized(this) {
                        if (generation != token) return false
                        vault.read(mid)
                    }
                    val other = gateway.profile(target)
                    if (other.mid == mid) Active(other, target) else null
                } catch (_: Exception) {
                    // Do not borrow main credentials when a saved assignment is unavailable.
                    null
                }
            }
            uses[purpose] = loaded[mid]
        }
        return synchronized(this) {
            if (generation != token) return false
            try {
                if (persist || effective !== session) vault.save(effective)
                else if (stored.value.selected != session.mid) vault.select(session.mid)
                stored.value = vault.roster()
            } catch (_: Exception) {
                throw AccountFailure("无法安全保存会话，未切换账号")
            }
            change(Identity.Signed(Active(profile, effective, uses)))
            true
        }
    }

    fun switchTo(token: Long, mid: Long, started: (okhttp3.Call) -> Unit = {}): Boolean {
        val session = synchronized(this) {
            if (generation != token || mid !in stored.value.ids) return false
            try { vault.read(mid) } catch (_: Exception) {
                throw AccountFailure("无法读取此账号，请移除后重新登录")
            }
        }
        try {
            return verify(token, session, persist = false, started = started)
        } catch (e: Expired) {
            synchronized(this) { if (generation == token) forget(mid, "登录已过期，请重新登录") }
            throw e
        }
    }

    @Synchronized
    fun removeSaved(mid: Long, expected: Roster) {
        if (stored.value !== expected || (current.value as? Identity.Signed)?.account?.profile?.mid == mid) return
        generation++
        forget(mid, "")
    }

    internal fun assign(token: Long, main: Active, purpose: Purpose, mid: Long,
                        started: (okhttp3.Call) -> Unit = {}): Boolean {
        val store = vault as? PurposeVault ?: throw AccountFailure("无法保存账号模式")
        fun valid() = token == generation && (current.value as? Identity.Signed)?.account === main
        val target = when (mid) {
            0L -> null
            main.profile.mid -> main
            else -> {
                val session = synchronized(this) {
                    if (!valid() || mid !in stored.value.ids) return false
                    store.read(mid)
                }
                val profile = api.observing(started).profile(session)
                if (profile.mid != mid) throw Expired()
                Active(profile, session)
            }
        }
        return synchronized(this) {
            if (!valid()) return false
            store.assign(main.profile.mid, purpose, mid)
            change(Identity.Signed(main.withAssignment(purpose, target)))
            true
        }
    }

    private fun owner(purpose: Purpose?): Active? {
        val main = (current.value as? Identity.Signed)?.account ?: return null
        return if (purpose == null) main else main.forUse(purpose)
    }

    private fun replace(active: Active, old: Session, updated: Session) = synchronized(this) {
        val main = owner(null) ?: throw Expired()
        val all = (listOf(main) + Purpose.entries.mapNotNull { main.forUse(it) }).distinct()
        if (active !in all || active.session !== old) throw Expired()
        if (vault is PurposeVault) vault.replace(updated)
        else if (main === active) vault.save(updated) else throw AccountFailure("无法保存授权")
        all.filter { it.profile.mid == old.mid }.forEach { it.update(updated) }
        // Invalidate switches or assignments which read this slot before the rotation.
        generation++
    }

    // Refresh only before a request, never replay a mutation. A failed grant leaves Web cookies intact.
    internal fun ensureGrant(active: Active, purpose: Purpose?, started: (okhttp3.Call) -> Unit,
                             force: Boolean = false) = synchronized(refreshLock) {
        if (owner(purpose) !== active) throw Expired()
        val old = active.session
        if (!force && old.canUseApp() && (old.refresh.isEmpty() ||
                old.canUseApp(System.currentTimeMillis() / 1000 + 300))) return@synchronized
        if (old.refresh.isBlank()) throw GrantRejected()
        val updated = scopedFor(active, purpose) {
            val gateway = observing(started)
            val fresh = gateway.refreshGrant(old)
            val checked = try { gateway.profile(fresh) } catch (_: Expired) {
                throw AccountFailure("刷新后的登录验证失败")
            }
            if (checked.mid != old.mid) throw AccountFailure("刷新授权账号不匹配")
            fresh
        }
        replace(active, old, updated)
    }

    private val refreshLock = Any()

    fun <T> scoped(active: Active, block: AccountApi.(Session) -> T): T = scopedFor(active, null, block)

    internal fun <T> scopedFor(active: Active, purpose: Purpose?, block: AccountApi.(Session) -> T): T {
        val original = active.session
        fun validate() {
            if (owner(purpose) !== active || active.session !== original) throw Expired()
        }
        validate()
        // A page may add its own cancellation observer. Keep the account guard as well.
        val calls = mutableListOf<okhttp3.Call>()
        val bound = api.guarded(::validate).observing { call ->
            synchronized(this) {
                validate()
                requests.add(call)
                calls.add(call)
            }
        }
        try {
            val value = bound.block(original)
            validate()
            return value
        } catch (e: GrantRejected) {
            synchronized(this) {
                validate()
                replace(active, original, original.webOnly())
            }
            throw e
        } catch (e: Expired) {
            synchronized(this) {
                validate()
                runCatching { forget(active.profile.mid, "登录已过期，请重新登录") }
            }
            throw e
        } catch (e: IOException) {
            validate()
            throw e
        } finally {
            synchronized(this) { calls.forEach { requests.remove(it) } }
        }
    }

    fun logout(expected: Identity = current.value): Boolean {
        val active = synchronized(this) {
            if (current.value !== expected) return false
            val previous = (expected as? Identity.Signed)?.account
            val mid = stored.value.selected
            if (mid == null) {
                if (expected !is Identity.Guest || !expected.retry) return false
                try { vault.clear() } catch (_: Exception) { return false }
                stored.value = Roster()
                change(Identity.Guest())
                return true
            }
            try { forget(mid, "") } catch (_: AccountFailure) { return false }
            previous
        }
        if (active == null) return true
        return runCatching { api.logout(active.session) }.isSuccess
    }
}
