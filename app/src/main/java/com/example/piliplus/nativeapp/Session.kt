package com.example.piliplus.nativeapp

import android.content.Context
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
              internal val accessKey: String = "", private val expires: Long = 0) {
    init {
        require(mid > 0 && sess.length in 1..4096 && csrf.length in 1..128)
        require(checksum.length <= 128 && accessKey.length <= 512 && expires >= 0)
        require(listOf(sess, csrf, checksum, accessKey).all { token ->
            token.all { it.code in 33..126 && it !in ";,\"\\" }
        })
    }

    fun cookie() = "SESSDATA=$sess; bili_jct=$csrf; DedeUserID=$mid" +
        (if (checksum.isNotBlank()) "; DedeUserID__ckMd5=$checksum" else "")

    internal fun canUseApp(now: Long = System.currentTimeMillis() / 1000) =
        accessKey.isNotEmpty() && expires > now

    fun encode() = JSONObject().put("id", mid).put("s", sess).put("c", csrf).put("m", checksum)
        .put("access", accessKey).put("until", expires)
        .toString().toByteArray()

    companion object {
        fun decode(bytes: ByteArray): Session {
            val fields = JSONObject(String(bytes))
            return Session(fields.getLong("id"), fields.getString("s"), fields.getString("c"), fields.optString("m"),
                fields.optString("access"), fields.optLong("until"))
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
) : Vault {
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

    private fun put(doc: JSONObject, session: Session) {
        val slots = doc.getJSONObject("slots")
        val id = session.mid.toString()
        val previous = slots.optJSONObject(id)?.getString("alias")
        val alias = previous ?: "piliplus.slot." + UUID.randomUUID()
        try {
            val data = Base64.encodeToString(seal(alias, session.encode()), Base64.NO_WRAP)
            slots.put(id, JSONObject().put("alias", alias).put("sealed", data))
            commit(doc.put("selected", session.mid))
        } catch (e: Exception) {
            if (previous == null) runCatching { destroy(alias) }
            throw e
        }
    }

    override fun save(session: Session) = put(load(), session)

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

class AccountFailure(message: String) : IOException(message)
class Expired : IOException()
class Profile(val mid: Long, val name: String, val face: String, internal val webKey: String = "")
class Active(val profile: Profile, internal val session: Session) {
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
        (current.value as? Identity.Signed)?.account?.apply {
            setReporting(false)
            personalize(false)
        }
        current.value = identity
        requests.forEach { it.cancel() }
        requests.clear()
    }

    private fun forget(mid: Long, reason: String) {
        val selected = stored.value.selected == mid
        if (selected) change(Identity.Guest(reason))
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
        val profile = api.observing(started).profile(session)
        if (session.mid != profile.mid) throw Expired()
        return synchronized(this) {
            if (generation != token) return false
            try {
                if (persist) vault.save(session)
                else if (stored.value.selected != session.mid) vault.select(session.mid)
                stored.value = vault.roster()
            } catch (_: Exception) {
                throw AccountFailure("无法安全保存会话，未切换账号")
            }
            change(Identity.Signed(Active(profile, session)))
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

    fun <T> scoped(active: Active, block: AccountApi.(Session) -> T): T {
        fun validate() {
            if ((current.value as? Identity.Signed)?.account !== active) throw Expired()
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
            val value = bound.block(active.session)
            validate()
            return value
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
