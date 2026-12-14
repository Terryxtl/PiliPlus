package com.example.piliplus.nativeapp

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MultiAccountTest {
    private val f = FakePortal()
    private val accounts = f.accounts
    private val second = Session(84, "second-test", "test-b")
    private val current get() = (accounts.state.value as Identity.Signed).account
    private fun add() {
        f.onCall = { FakePortal.profile.replace("42", "84") }
        assertTrue(accounts.verify(accounts.ticket(), second))
    }

    @Test fun encryptedLegacyMigrationIndependentKeysAndSelectiveRemoval() {
        val dir = ApplicationProvider.getApplicationContext<PiliApp>().noBackupFilesDir
        val file = dir.resolve("legacy-test")
        val keys = mutableMapOf<String, SecretKey>()
        fun key(alias: String) = keys.getOrPut(alias) { KeyGenerator.getInstance("AES").apply { init(256) }.generateKey() }
        val alias = "piliplus.session.v1"
        val old = Session(42, "test-legacy", "test-a")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(alias))
        cipher.updateAAD(alias.toByteArray())
        file.writeBytes(cipher.iv + cipher.doFinal(old.encode()))
        fun vault() = EncryptedVault(file, ::key) { keys.remove(it) }
        val store = vault()
        assertEquals(old.cookie(), store.read()?.cookie())
        val firstKey = keys.keys.single { it != alias }
        store.save(second)
        store.save(second)
        assertEquals(3, keys.size)
        assertEquals(Roster(84, listOf(42, 84)), vault().roster())
        assertFalse(file.readText().contains("second-test"))
        store.select(42)
        assertEquals(old.cookie(), vault().read()?.cookie())
        keys.remove(firstKey)
        assertTrue(runCatching { store.read(42) }.isFailure)
        assertEquals(second.cookie(), store.read(84).cookie())
        store.remove(42)
        assertFalse(keys.containsKey(firstKey))
        assertNull(vault().read())
        store.select(84)
        store.remove(84)
        assertTrue(keys.isEmpty())
        assertFalse(file.exists())
    }

    @Test fun freshOwnerAfterSwitchRejectsOldHeartbeatAndQueuedLogout() {
        val first = f.signIn()
        val previous = accounts.state.value
        first.reportHistory.value = true
        add()
        assertFalse(first.reportHistory.value)
        assertFalse(current.reportHistory.value)
        assertFalse(accounts.logout(previous))
        assertEquals(84L, current.profile.mid)
        f.onCall = { FakePortal.profile }
        assertTrue(accounts.switchTo(accounts.ticket(), 42))
        assertNotSame(first, current)
        val n = f.calls.size
        assertThrows(Expired::class.java) { accounts.scoped(first) { heartbeat(it, "BV17x411w7KC", 19, 3) } }
        assertEquals(n, f.calls.size)
        f.onCall = { """{"code":0}""" }
        accounts.scoped(current) { heartbeat(it, "BV17x411w7KC", 19, 3) }
        assertEquals(first.session.cookie(), f.calls.last().header("Cookie"))
        assertTrue(accounts.logout())
        assertFalse(accounts.logout())
        assertEquals(1, f.calls.count { it.url.encodedPath == "/login/exit/v2" })
        assertEquals(Roster(null, listOf(84)), f.vault.roster())
        val restart = Accounts(accounts.api, f.vault)
        restart.restore()
        assertTrue(restart.state.value is Identity.Guest)
    }

    @Test fun failedSwitchPreservesCurrentAndOnlyDropsInvalidTarget() {
        f.signIn()
        add()
        val owner = current
        f.onCall = { throw IOException("test network") }
        assertThrows(IOException::class.java) { accounts.switchTo(accounts.ticket(), 42) }
        assertEquals(Roster(84, listOf(42, 84)), accounts.roster.value)
        val cancelled = accounts.ticket()
        accounts.cancel(cancelled)
        assertFalse(accounts.switchTo(cancelled, 42))
        f.onCall = { FakePortal.profile.replace("42", "81") }
        assertThrows(Expired::class.java) { accounts.switchTo(accounts.ticket(), 42) }
        assertSame(owner, current)
        assertEquals(Roster(84, listOf(84)), f.vault.roster())
    }

    @Test fun switchInFlightCannotSendOldProgressOrClearNewSession() {
        val first = f.signIn()
        val entered = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val task = FutureTask {
            runCatching {
                accounts.scoped(first) {
                    entered.countDown()
                    check(resume.await(5, TimeUnit.SECONDS))
                    heartbeat(it, "BV17x411w7KC", 19, 5)
                }
            }.exceptionOrNull()
        }
        Thread(task).start()
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        add()
        resume.countDown()
        assertTrue(task.get(5, TimeUnit.SECONDS) is Expired)
        assertTrue(f.calls.none { it.method == "POST" })
        assertEquals(84L, current.profile.mid)
    }

    @Test fun lateExpiredResponseCannotExpireNewOrReauthenticatedOwner() {
        val first = f.signIn()
        f.onCall = {
            f.onCall = { FakePortal.profile }
            accounts.verify(accounts.ticket(), Session(42, "replacement", "test-c"))
            """{"code":-101}"""
        }
        assertThrows(Expired::class.java) { accounts.messages(first, Inbox.REPLIES, null, null) }
        assertNotSame(first, current)
        assertEquals(listOf(42L), accounts.roster.value.ids)
        assertTrue(current.session.cookie().contains("replacement"))
    }
}
