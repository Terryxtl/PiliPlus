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
    fun addOnly(session: Session) {
        throw AccountFailure("当前存储不支持仅添加")
    }
    fun selectMode(main: Long, quick: Boolean) {
        throw AccountFailure("当前存储不支持此模式")
    }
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

    override fun addOnly(session: Session) = put(load(), session, select = false)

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

    override fun selectMode(main: Long, quick: Boolean) {
        val doc = load()
        require(main == 0L || doc.obj("slots").has(main.toString()))
        if (quick) {
            val settings = JSONObject()
            Purpose.entries.forEach { settings.put(it.name, main) }
            doc.put("uses", doc.obj("uses").put(main.toString(), settings))
        }
        commit(doc.put("selected", main))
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
        val uses = doc.obj("uses")
        if (doc.optLong("selected") == mid) {
            doc.remove("selected")
            // Logout/expiry must never silently reactivate an older guest configuration.
            uses.remove("0")
        }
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

    internal fun explicit(purpose: Purpose) = purpose in uses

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

    internal fun renewed(fresh: Active): Active {
        val root = if (profile.mid == fresh.profile.mid) fresh else this
        return root.rebind(uses.mapValues { (_, role) ->
            if (role?.profile?.mid == fresh.profile.mid) fresh else role
        })
    }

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
    internal var personalization by androidx.compose.runtime.mutableStateOf<Any?>(null)
        private set
    internal fun personalize(enabled: Boolean) {
        personalization = if (enabled) Any() else null
        personalized.value = enabled
    }
    internal val unread = Unread()
}

sealed interface Identity {
    data object Checking : Identity
    class Guest(val reason: String = "", val retry: Boolean = false,
                internal val roles: Map<Purpose, Active?> = emptyMap(),
                internal val pending: Map<Purpose, Long> = emptyMap()) : Identity
    class Signed(val account: Active, internal val pending: Map<Purpose, Long> = emptyMap()) : Identity
}

// A guest has no main session even when one or more roles are authenticated.
internal fun Identity.forUse(purpose: Purpose): Active? = when (this) {
    is Identity.Signed -> account.forUse(purpose)
    is Identity.Guest -> roles[purpose]
    Identity.Checking -> null
}

internal fun Identity.pendingUses(): Map<Purpose, Long> = when (this) {
    is Identity.Signed -> pending
    is Identity.Guest -> pending
    Identity.Checking -> emptyMap()
}

private fun Identity.rebound(purpose: Purpose? = null, target: Active? = null, remove: Long? = null): Identity {
    val pending = pendingUses().filter { it.key != purpose && it.value != remove }
    return when (this) {
        is Identity.Signed -> Identity.Signed(if (remove != null) account.without(remove)
            else account.withAssignment(requireNotNull(purpose), target), pending)
        is Identity.Guest -> {
            val next = if (remove != null) roles.filterValues { it?.profile?.mid != remove }
                else roles + (requireNotNull(purpose) to target)
            Identity.Guest(reason, retry, next.mapValues { (_, a) -> a?.let { Active(it.profile, it.session) } }, pending)
        }
        Identity.Checking -> throw Expired()
    }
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
        when (val previous = current.value) {
            is Identity.Signed -> previous.account.revokeConsent()
            is Identity.Guest -> previous.roles.values.filterNotNull().forEach { it.revokeConsent() }
            Identity.Checking -> Unit
        }
        current.value = identity
        requests.forEach { it.cancel() }
        requests.clear()
    }

    private fun forget(mid: Long, reason: String) {
        val selected = stored.value.selected == mid
        if (selected) change(Identity.Guest(reason))
        else current.value.let { identity ->
            if (mid in identity.pendingUses().values || Purpose.entries.any { identity.forUse(it)?.profile?.mid == mid })
                change(identity.rebound(remove = mid))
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
            change(Identity.Checking)
            ticket()
        }
        try {
            val session = synchronized(this) {
                if (token != generation) return
                stored.value = vault.roster()
                vault.read()
            }
            if (session == null) activate(token, null, api)
            else verify(token, session, persist = false)
        } catch (e: Exception) {
            synchronized(this) {
                if (token != generation) return
                if (e is Expired) {
                    stored.value.selected?.let { runCatching { forget(it, "登录已过期，请重新登录") } }
                } else change(Identity.Guest("暂时无法验证账号，正在使用游客模式", retry = true))
            }
        }
    }

    // The dedicated add-only route must never select a new main, including a first guest login.
    internal fun login(token: Long, session: Session, addOnly: Boolean, started: (okhttp3.Call) -> Unit): Boolean {
        if (!addOnly) return verify(token, session, started = started)
        val store = vault as? PurposeVault ?: throw AccountFailure("无法仅添加账号")
        synchronized(this) { if (generation != token) return false }
        val fresh = checked(token, api.observing(started), session, renewable = false) ?: return false
        return synchronized(this) {
            if (generation != token) return false
            val next = when (val current = current.value) {
                is Identity.Signed -> Identity.Signed(current.account.renewed(fresh), current.pending)
                is Identity.Guest -> {
                    if (current.retry) return false
                    val roles = current.roles.mapValues { (_, role) ->
                        role?.let { if (it.profile.mid == session.mid) fresh else it }
                            ?.let { Active(it.profile, it.session) }
                    }
                    Identity.Guest(roles = roles, pending = current.pending)
                }
                Identity.Checking -> return false
            }
            store.addOnly(session)
            stored.value = store.roster()
            change(next)
            true
        }
    }

    fun verify(token: Long, session: Session, persist: Boolean = true,
               started: (okhttp3.Call) -> Unit = {}): Boolean {
        synchronized(this) { if (token != generation) return false }
        val gateway = api.observing(started)
        val main = checked(token, gateway, session, renewable = !persist) ?: return false
        return activate(token, main, gateway, save = persist || main.session !== session)
    }

    private fun checked(token: Long, gateway: AccountApi, session: Session, renewable: Boolean): Active? {
        var effective = session
        val profile = try {
            gateway.profile(session)
        } catch (expired: Expired) {
            // Only a previously verified slot can be renewed. Never refresh an import.
            if (!renewable || session.refresh.isEmpty()) throw expired
            synchronized(this) { if (token != generation) return null }
            effective = try { gateway.refreshGrant(session) } catch (_: GrantRejected) { throw expired }
            synchronized(this) { if (token != generation) return null }
            gateway.profile(effective)
        }
        if (session.mid != profile.mid) throw Expired()
        return Active(profile, effective)
    }

    private fun activate(token: Long, main: Active?, gateway: AccountApi, save: Boolean = false,
                         switchGuest: Boolean = false, quick: Boolean = false): Boolean {
        val id = main?.profile?.mid ?: 0L
        val store = vault as? PurposeVault
        val settings = synchronized(this) {
            if (generation != token) return false
            if (quick) Purpose.entries.associateWith { id } else store?.assignments(id).orEmpty()
        }
        // Verify each shared UID once. A temporary failure keeps the encrypted slot for retry.
        val loaded = mutableMapOf<Long, Active?>()
        val expired = mutableSetOf<Long>()
        val rotations = mutableListOf<Session>()
        val pending = mutableMapOf<Purpose, Long>()
        for (mid in settings.values.distinct()) {
            if (mid == 0L || mid == id) continue
            loaded[mid] = try {
                val target = synchronized(this) {
                    if (generation != token) return false
                    vault.read(mid).also { require(it.mid == mid) }
                }
                val other = checked(token, gateway, target, renewable = true) ?: return false
                if (other.session !== target) rotations.add(other.session)
                other
            } catch (_: Expired) {
                expired.add(mid)
                null
            } catch (_: Exception) {
                null
            }
        }
        val uses = settings.mapValues { (purpose, mid) ->
            when (mid) {
                0L -> null
                id -> main
                else -> loaded[mid]?.let { Active(it.profile, it.session) }
                    .also { if (it == null && mid !in expired) pending[purpose] = mid }
            }
        }
        return synchronized(this) {
            if (generation != token) return false
            try {
                rotations.forEach { requireNotNull(store).replace(it) }
                if (save && main != null) vault.save(main.session)
                when {
                    switchGuest || quick -> requireNotNull(store).selectMode(id, quick)
                    main != null && !save && stored.value.selected != id -> vault.select(id)
                }
                expired.forEach { vault.remove(it) }
                stored.value = vault.roster()
            } catch (_: Exception) {
                throw AccountFailure("无法安全保存会话，请重新验证")
            }
            change(if (main == null) Identity.Guest(roles = uses, pending = pending)
                else Identity.Signed(Active(main.profile, main.session, uses), pending))
            true
        }
    }

    internal fun switchMode(token: Long, mid: Long, quick: Boolean, started: (okhttp3.Call) -> Unit = {}): Boolean {
        if (vault !is PurposeVault) throw AccountFailure("无法保存账号模式")
        val gateway = api.observing(started)
        if (mid == 0L) return activate(token, null, gateway, switchGuest = true, quick = quick)
        if (!quick) return switchTo(token, mid, started)
        val session = synchronized(this) {
            if (token != generation || mid !in stored.value.ids) return false
            vault.read(mid).also { require(it.mid == mid) }
        }
        val main = checkSelection(token, gateway, session) ?: return false
        return activate(token, main, gateway, save = main.session !== session, quick = true)
    }

    private fun checkSelection(token: Long, gateway: AccountApi, session: Session): Active? = try {
        checked(token, gateway, session, renewable = true)
    } catch (e: Expired) {
        synchronized(this) { if (generation == token) forget(session.mid, "登录已过期，请重新登录") }
        throw e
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
        val expected = current.value
        if ((expected as? Identity.Signed)?.account !== main) return false
        return assign(token, expected, purpose, mid, started)
    }

    internal fun assign(token: Long, expected: Identity, purpose: Purpose, mid: Long,
                        started: (okhttp3.Call) -> Unit = {}): Boolean {
        val store = vault as? PurposeVault ?: throw AccountFailure("无法保存账号模式")
        val main = (expected as? Identity.Signed)?.account
        val selector = main?.profile?.mid ?: 0L
        fun valid() = token == generation && current.value === expected && expected !== Identity.Checking &&
            (stored.value.selected ?: 0L) == selector && (expected as? Identity.Guest)?.retry != true
        val session = synchronized(this) {
            if (!valid() || mid != 0L && mid !in stored.value.ids) return false
            if (mid == 0L || mid == selector) null else store.read(mid).also { require(it.mid == mid) }
        }
        val target = when {
            mid == 0L -> null
            session == null -> main
            else -> checkSelection(token, api.observing(started), session) ?: return false
        }
        return synchronized(this) {
            if (!valid()) return false
            if (session != null && target != null && target.session !== session) {
                store.replace(target.session)
                Purpose.entries.mapNotNull(expected::forUse).filter { it.profile.mid == mid }.forEach { it.update(target.session) }
            }
            store.assign(selector, purpose, mid)
            change(expected.rebound(purpose, target))
            true
        }
    }

    internal fun playbackOwner(main: Active?, purpose: Purpose, expected: Identity = current.value): Active? =
        if (main != null) main.forUse(purpose) else (expected as? Identity.Guest)?.forUse(purpose)

    private fun owner(purpose: Purpose?): Active? =
        if (purpose == null) (current.value as? Identity.Signed)?.account else current.value.forUse(purpose)

    private fun replace(active: Active, old: Session, updated: Session) = synchronized(this) {
        val main = owner(null)
        val all = (listOfNotNull(main) + Purpose.entries.mapNotNull { owner(it) }).distinct()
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
