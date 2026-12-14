package com.example.piliplus.nativeapp

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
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
class Session(val mid: Long, private val sess: String, val csrf: String, private val checksum: String = "") {
    init {
        require(mid > 0 && sess.length in 1..4096 && csrf.length in 1..128)
        require(listOf(sess, csrf, checksum).all { token ->
            token.all { it.code in 33..126 && it !in ";,\"\\" }
        })
    }

    fun cookie() = "SESSDATA=$sess; bili_jct=$csrf; DedeUserID=$mid" +
        (if (checksum.isNotBlank()) "; DedeUserID__ckMd5=$checksum" else "")

    fun encode() = JSONObject().put("id", mid).put("s", sess).put("c", csrf).put("m", checksum)
        .toString().toByteArray()

    companion object {
        fun decode(bytes: ByteArray): Session {
            val fields = JSONObject(String(bytes))
            return Session(fields.getLong("id"), fields.getString("s"), fields.getString("c"), fields.optString("m"))
        }
    }
}

interface Vault {
    fun read(): Session?
    fun save(session: Session)
    fun clear()
}

private const val ALIAS = "piliplus.session.v1"

private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

private fun deviceKey(): SecretKey {
    val existing = keyStore().getKey(ALIAS, null) as? SecretKey
    if (existing != null) return existing
    val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
    generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256)
        .setRandomizedEncryptionRequired(true)
        .build())
    return generator.generateKey()
}

class EncryptedVault(
    file: File,
    private val key: () -> SecretKey,
    private val destroy: () -> Unit
) : Vault {
    constructor(context: Context) : this(context.noBackupFilesDir.resolve("session.v1"), ::deviceKey,
        { keyStore().deleteEntry(ALIAS) })

    private val storage = AtomicFile(file)
    private val aad = ALIAS.toByteArray()

    override fun save(session: Session) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad)
        require(cipher.iv.size == 12)
        val bytes = cipher.iv + cipher.doFinal(session.encode())
        val out = storage.startWrite()
        try {
            out.write(bytes)
            storage.finishWrite(out)
        } catch (e: Exception) {
            storage.failWrite(out)
            throw e
        }
    }

    override fun read(): Session? {
        val bytes = try { storage.readFully() } catch (_: FileNotFoundException) { return null }
        require(bytes.size in 29..16384)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(aad)
        return Session.decode(cipher.doFinal(bytes, 12, bytes.size - 12))
    }

    override fun clear() {
        storage.delete()
        destroy()
        check(!storage.baseFile.exists())
    }
}

class AccountFailure(message: String) : IOException(message)
class Expired : IOException()
class Profile(val mid: Long, val name: String, val face: String)
class Active(val profile: Profile, internal val session: Session) {
    // A fresh login or process restart always requires a new opt-in.
    val reportHistory = MutableStateFlow(false)
}

sealed interface Identity {
    data object Checking : Identity
    class Guest(val reason: String = "", val retry: Boolean = false) : Identity
    class Signed(val account: Active) : Identity
}

class Accounts(val api: AccountApi, private val vault: Vault) {
    private val current = MutableStateFlow<Identity>(Identity.Checking)
    val state: StateFlow<Identity> = current
    private var generation = 0L

    @Synchronized
    fun ticket() = ++generation

    @Synchronized
    fun cancel(token: Long) {
        if (token == generation) generation++
    }

    private fun clearLocal(reason: String) {
        (current.value as? Identity.Signed)?.account?.reportHistory?.value = false
        current.value = Identity.Guest(reason)
        runCatching { vault.clear() }.onFailure {
            current.value = Identity.Guest("未能彻底清除本机登录信息，请在系统设置中清除应用数据")
        }
    }

    fun restore() {
        val token = synchronized(this) {
            if (current.value is Identity.Signed) return
            current.value = Identity.Checking
            ticket()
        }
        val stored = try { synchronized(this) { vault.read() } } catch (_: Exception) {
            synchronized(this) { if (token == generation) clearLocal("本机登录信息不可用，请重新登录") }
            return
        }
        if (stored == null) {
            synchronized(this) { if (token == generation) current.value = Identity.Guest() }
            return
        }
        try {
            verify(token, stored, persist = false)
        } catch (e: Exception) {
            synchronized(this) {
                if (token != generation) return
                if (e is Expired) clearLocal("登录已过期，请重新登录")
                else current.value = Identity.Guest("暂时无法验证账号，正在使用游客模式", retry = true)
            }
        }
    }

    fun verify(token: Long, session: Session, persist: Boolean = true): Boolean {
        val profile = api.profile(session)
        if (session.mid != profile.mid) throw Expired()
        return synchronized(this) {
            if (generation != token || current.value is Identity.Signed) return false
            if (persist) {
                try { vault.save(session) } catch (_: Exception) {
                    clearLocal("无法安全保存会话")
                    throw AccountFailure("无法安全保存会话，未登录")
                }
            }
            generation++
            current.value = Identity.Signed(Active(profile, session))
            true
        }
    }

    fun <T> scoped(active: Active, block: AccountApi.(Session) -> T): T {
        fun validate() {
            if ((current.value as? Identity.Signed)?.account !== active) throw Expired()
        }
        validate()
        try {
            val value = api.block(active.session)
            validate()
            return value
        } catch (e: Expired) {
            synchronized(this) {
                validate()
                generation++
                clearLocal("登录已过期，请重新登录")
            }
            throw e
        }
    }

    fun logout(): Boolean {
        val active = synchronized(this) {
            val previous = current.value as? Identity.Signed
            generation++
            clearLocal("")
            previous?.account
        }
        if (active == null) return true
        return runCatching { api.logout(active.session) }.isSuccess
    }
}
