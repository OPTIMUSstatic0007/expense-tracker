package com.aditya.houseledger.platform

/** A document the user picked. [uri] is only meaningful to the gateway that returned it; [displayName] is for people. */
data class FileRef(val uri: String, val displayName: String)

/** A folder the user picked once; the app may keep writing into it until they take that away. */
data class FolderRef(val uri: String, val displayName: String)

/** Files outside the app, always chosen by the user (Downloads, Drive, a pendrive). Null means they cancelled. */
interface FileGateway {
    suspend fun createDocument(suggestedName: String, mime: String): FileRef?
    suspend fun openDocument(mimes: List<String>): FileRef?

    /** Replaces the document's content. Throws when it could not be written completely. */
    suspend fun write(ref: FileRef, bytes: ByteArray)

    /** Throws when the file can't be read or is far larger than anything this app writes. */
    suspend fun read(ref: FileRef): ByteArray

    suspend fun pickFolder(): FolderRef?

    /** Adds a new file; one already there with that name is kept and the new one gets another name. */
    suspend fun writeInFolder(folder: FolderRef, name: String, bytes: ByteArray)
}
