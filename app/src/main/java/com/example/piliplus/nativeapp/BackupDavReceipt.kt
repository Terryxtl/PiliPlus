package com.example.piliplus.nativeapp

import androidx.sqlite.execSQL
import java.security.MessageDigest
import java.util.UUID

// Keep only the digest of the intended payload and an opaque destination key. No
// request body, settings, password, session or recoverable URL in this table.
private fun ByteArray.digest() = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }

internal fun davTarget(owner: Long, user: String, url: String) =
    "$owner/${user.length}/$user/$url".toByteArray().digest()

internal data class UploadReceipt(val target: String, val id: String, val digest: String)

internal fun Library.pendingUpload(target: String): UploadReceipt? = backupDatabase { db ->
    db.execSQL("CREATE TABLE IF NOT EXISTS pending_upload(target TEXT PRIMARY KEY, id TEXT, digest TEXT)")
    db.prepare("SELECT id,digest FROM pending_upload WHERE target=?").use {
        it.bindText(1, target)
        if (it.step()) UploadReceipt(target, it.getText(0), it.getText(1)) else null
    }
}

private val sending = mutableSetOf<String>()

private fun Library.startUpload(target: String, bytes: ByteArray): UploadReceipt {
    val receipt = UploadReceipt(target, UUID.randomUUID().toString(), bytes.digest())
    backupTransaction {
        requireBackup(pendingUpload(target) == null, "上次上传尚未核对，已停止写入")
        backupDatabase { db ->
            db.prepare("INSERT INTO pending_upload VALUES(?,?,?)").use {
                it.bindText(1, target)
                it.bindText(2, receipt.id)
                it.bindText(3, receipt.digest)
                it.step()
            }
        }
    }
    return receipt
}

internal fun Library.dismissUpload(receipt: UploadReceipt) = synchronized(sending) {
    requireBackup(receipt.target !in sending, "仍在上传中，请稍后再试")
    clearReceipt(receipt)
}

private fun Library.clearReceipt(receipt: UploadReceipt) = backupTransaction {
    requireBackup(pendingUpload(receipt.target) == receipt, "上传记录已变化，请重新查看")
    backupDatabase { db ->
        db.prepare("DELETE FROM pending_upload WHERE target=? AND id=?").use {
            it.bindText(1, receipt.target)
            it.bindText(2, receipt.id)
            it.step()
        }
    }
}

internal fun Library.verifyUpload(client: WebDavClient, name: String, owner: Long, receipt: UploadReceipt) {
    requireBackup(client.target(owner, name) == receipt.target, "目标已变化，请重新核对")
    requireBackup(client.download(name).digest() == receipt.digest, "云端内容与上次上传不一致，请先下载检查，未写入云端")
    dismissUpload(receipt)
}

internal fun Library.uploadBackup(client: WebDavClient, name: String, owner: Long, bytes: ByteArray, existing: DavFile?) {
    val target = client.target(owner, name)
    synchronized(sending) { requireBackup(sending.add(target), "仍在上传中，请稍后再试") }
    var receipt: UploadReceipt? = null
    try {
        requireBackup(pendingUpload(target) == null, "请先核对上次上传")
        client.prepare()
        client.uploadChecked(name, bytes, existing) {
            receipt = startUpload(target, bytes)
        }
        clearReceipt(requireNotNull(receipt))
    } catch (failure: Exception) {
        val pending = receipt ?: throw failure
        if (failure is DavPutRejected) {
            clearReceipt(pending)
            throw failure
        }
        throw BackupError("上传结果未确认，请核对上次上传。未自动重传。" + webDavMessage(failure))
    } finally {
        synchronized(sending) { sending.remove(target) }
    }
}
