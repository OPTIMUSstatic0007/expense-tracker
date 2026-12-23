package com.aditya.houseledger.platform

/** A document the user picked. [uri] is only meaningful to the gateway that returned it; [displayName] is for people. */
data class FileRef(val uri: String, val displayName: String)

/** Files outside the app, always chosen by the user (Downloads, Drive, a pendrive). Null means they cancelled. */
interface FileGateway {
    suspend fun createDocument(suggestedName: String, mime: String): FileRef?
    suspend fun openDocument(mimes: List<String>): FileRef?

    /** Replaces the document's content. Throws when it could not be written completely. */
    suspend fun write(ref: FileRef, bytes: ByteArray)
    suspend fun read(ref: FileRef): ByteArray
}
