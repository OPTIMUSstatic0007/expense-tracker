package com.aditya.houseledger.ui.backup

import com.aditya.houseledger.platform.BackupPlatform
import com.aditya.houseledger.platform.FileGateway
import com.aditya.houseledger.platform.FileRef
import com.aditya.houseledger.platform.SecretStore

class FakeFileGateway : FileGateway {
    val saved = linkedMapOf<String, ByteArray>()
    var toOpen: ByteArray? = null
    var cancel = false
    var failWrite = false

    override suspend fun createDocument(suggestedName: String, mime: String) = if (cancel) null else FileRef(suggestedName, suggestedName)
    override suspend fun openDocument(mimes: List<String>) = if (cancel || toOpen == null) null else FileRef("open", "picked.hlbackup")
    override suspend fun write(ref: FileRef, bytes: ByteArray) {
        if (failWrite) throw java.io.IOException("disk full")
        saved[ref.uri] = bytes
    }
    override suspend fun read(ref: FileRef): ByteArray = toOpen!!
}

class FakeSecretStore : SecretStore {
    val values = mutableMapOf<String, String>()
    override suspend fun get(key: String) = values[key]?.toCharArray()
    override suspend fun put(key: String, value: CharArray) { values[key] = value.concatToString() }
    override suspend fun remove(key: String) { values.remove(key) }
}

fun fakePlatform(files: FakeFileGateway = FakeFileGateway(), secrets: FakeSecretStore = FakeSecretStore()) = BackupPlatform(files, secrets)
