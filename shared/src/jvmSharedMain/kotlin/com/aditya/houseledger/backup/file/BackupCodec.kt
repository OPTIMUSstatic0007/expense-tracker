package com.aditya.houseledger.backup.file

import com.aditya.houseledger.backup.snapshot.BackupManifest
import com.aditya.houseledger.backup.snapshot.BackupSnapshot
import com.aditya.houseledger.data.HouseLedgerDatabase
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

sealed class BackupError(message: String) : Exception(message) {
    object WrongSecret : BackupError("wrong password or recovery key")
    object Corrupt : BackupError("backup file is damaged")
    data class NewerSchema(val fileSchema: Int, val appSchema: Int) :
        BackupError("backup is from a newer app (schema $fileSchema, this app $appSchema)")
    object NotABackup : BackupError("not a HouseLedger backup file")

    /** Magic matches but the container format is newer than this app understands. */
    data class NewerFormat(val fileFormat: Int, val appFormat: Int) :
        BackupError("backup file format $fileFormat is newer than this app understands (format $appFormat)")
}

/**
 * The `.hlbackup` file:
 * `"HLBK"` | formatVersion(1) | headerLen(4, BE) | headerJson | iv(12) | AES-256-GCM(zip) + 16-byte tag.
 * The GCM AAD is every byte before the iv. The 32-byte data key is wrapped twice in the header, once under
 * PBKDF2(password) and once under PBKDF2(recovery key), each with its own salt and iv.
 * Plaintext is a zip: `manifest.json` plus one JSON file per table, checked against `manifest.sha256`.
 *
 * Platform notes (for the Windows reader): the PBKDF2-HMAC-SHA256 password bytes are the UTF-8 encoding of the
 * string exactly as typed, with no Unicode normalization (no NFC/NFKC, no trimming). The recovery key is the
 * exception: it is normalized by [RecoveryKey.normalize] first (dashes/case/spaces stripped). Format byte 0 or any
 * non-"HLBK" prefix is [BackupError.NotABackup]; a format byte above 1 is [BackupError.NewerFormat]. A header may
 * carry at most [MAX_KEY_SLOTS] key slots.
 */
object BackupCodec {
    private const val FORMAT_VERSION = 1
    internal const val DEFAULT_ITERATIONS = 310_000
    private const val KDF = "PBKDF2-HMAC-SHA256"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val KEY_LEN = 32
    private const val TAG_BITS = 128
    private const val PREFIX_LEN = 4 + 1 + 4
    private const val MAX_HEADER = 64 * 1024
    private const val MAX_KEY_SLOTS = 4
    private const val MAX_ITERATIONS = 10_000_000
    private const val MAX_PLAINTEXT = 1L shl 30
    private val MAGIC = byteArrayOf('H'.code.toByte(), 'L'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
    private val random = SecureRandom()

    /** Fixed configuration: files written today must still decode after fields are added later. */
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    @Serializable
    private class KeySlot(val type: String, val salt: String, val iv: String, val wrapped: String)

    @Serializable
    private class Header(val kdf: String, val iterations: Int, val keys: List<KeySlot>)

    private class Part<T>(val file: String, val serializer: KSerializer<List<T>>, val get: (BackupSnapshot) -> List<T>)

    private val parts: List<Part<*>> = listOf(
        Part("household.json", ListSerializer(com.aditya.houseledger.data.entities.HouseholdEntity.serializer())) { it.household },
        Part("members.json", ListSerializer(com.aditya.houseledger.data.entities.MemberEntity.serializer())) { it.members },
        Part("wallets.json", ListSerializer(com.aditya.houseledger.data.entities.WalletEntity.serializer())) { it.wallets },
        Part("categories.json", ListSerializer(com.aditya.houseledger.data.entities.CategoryEntity.serializer())) { it.categories },
        Part("tags.json", ListSerializer(com.aditya.houseledger.data.entities.TagEntity.serializer())) { it.tags },
        Part("entry_tags.json", ListSerializer(com.aditya.houseledger.data.entities.EntryTagEntity.serializer())) { it.entryTags },
        Part("entries.json", ListSerializer(com.aditya.houseledger.data.entities.EntryEntity.serializer())) { it.entries },
        Part("budgets.json", ListSerializer(com.aditya.houseledger.data.entities.BudgetEntity.serializer())) { it.budgets },
        Part("recurring_rules.json", ListSerializer(com.aditya.houseledger.data.entities.RecurringRuleEntity.serializer())) { it.recurringRules },
    )

    /** Wipes [password] once used. [recoveryKey] may be formatted (dashes, lower case); it is normalized. */
    fun encode(
        snapshot: BackupSnapshot,
        password: CharArray,
        recoveryKey: String,
        iterations: Int = DEFAULT_ITERATIONS,
    ): ByteArray = encodeInternal(snapshot, password, recoveryKey, iterations) { }

    /** Test hook: lets a test alter the zip contents after checksums were computed. */
    internal fun encodeForTest(
        snapshot: BackupSnapshot,
        password: CharArray,
        recoveryKey: String,
        iterations: Int,
        tamper: (MutableMap<String, ByteArray>) -> Unit,
    ): ByteArray = encodeInternal(snapshot, password, recoveryKey, iterations, tamper)

    private fun encodeInternal(
        snapshot: BackupSnapshot,
        password: CharArray,
        recoveryKey: String,
        iterations: Int,
        tamper: (MutableMap<String, ByteArray>) -> Unit,
    ): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        val normalizedKey = RecoveryKey.normalize(recoveryKey)
        require(RecoveryKey.isValid(normalizedKey)) { "not a recovery key" }
        val recoveryChars = normalizedKey.toCharArray()
        val dataKey = ByteArray(KEY_LEN).also { random.nextBytes(it) }
        try {
            val files = linkedMapOf<String, ByteArray>()
            for (p in parts) files[p.file] = encodePart(p, snapshot)
            val manifest = snapshot.manifest.copy(sha256 = files.mapValues { sha256Hex(it.value) })
            val all = linkedMapOf<String, ByteArray>("manifest.json" to json.encodeToString(BackupManifest.serializer(), manifest).encodeToByteArray())
            all.putAll(files)
            tamper(all)
            val plain = zip(all)

            val header = Header(
                KDF, iterations,
                listOf(wrap("password", password, dataKey, iterations), wrap("recovery", recoveryChars, dataKey, iterations)),
            )
            val headerBytes = json.encodeToString(Header.serializer(), header).encodeToByteArray()
            val prefix = ByteBuffer.allocate(PREFIX_LEN + headerBytes.size)
                .put(MAGIC).put(FORMAT_VERSION.toByte()).putInt(headerBytes.size).put(headerBytes).array()
            val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
            val cipher = gcm(Cipher.ENCRYPT_MODE, dataKey, iv, prefix)
            return prefix + iv + cipher.doFinal(plain)
        } finally {
            dataKey.fill(0)
            password.fill('\u0000')
            recoveryChars.fill('\u0000')
        }
    }

    /** Tries [secret] as the password, then as the recovery key. Wipes [secret] when done. */
    fun decode(bytes: ByteArray, secret: CharArray): BackupSnapshot {
        val recoveryChars = RecoveryKey.normalize(String(secret)).toCharArray()
        try {
            val header = parseHeader(bytes) ?: throw BackupError.NotABackup
            if (secret.isEmpty()) throw BackupError.WrongSecret
            val headerEnd = PREFIX_LEN + ByteBuffer.wrap(bytes, 5, 4).int

            val dataKey = unwrapDataKey(header, secret, recoveryChars) ?: throw BackupError.WrongSecret
            try {
                if (bytes.size < headerEnd + IV_LEN + TAG_BITS / 8) throw BackupError.Corrupt
                val plain = try {
                    val iv = bytes.copyOfRange(headerEnd, headerEnd + IV_LEN)
                    val aad = bytes.copyOfRange(0, headerEnd)
                    gcm(Cipher.DECRYPT_MODE, dataKey, iv, aad).doFinal(bytes, headerEnd + IV_LEN, bytes.size - headerEnd - IV_LEN)
                } catch (e: GeneralSecurityException) {
                    throw BackupError.Corrupt
                }
                return readSnapshot(plain)
            } finally {
                dataKey.fill(0)
            }
        } finally {
            secret.fill('\u0000')
            recoveryChars.fill('\u0000')
        }
    }

    private fun parseHeader(bytes: ByteArray): Header? {
        if (bytes.size < PREFIX_LEN) return null
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
        val format = bytes[4].toInt() and 0xFF
        if (format > FORMAT_VERSION) throw BackupError.NewerFormat(format, FORMAT_VERSION)
        if (format != FORMAT_VERSION) return null
        val len = ByteBuffer.wrap(bytes, 5, 4).int
        if (len <= 0 || len > MAX_HEADER || PREFIX_LEN.toLong() + len > bytes.size) return null
        return try {
            val h = json.decodeFromString(Header.serializer(), String(bytes, PREFIX_LEN, len, Charsets.UTF_8))
            if (h.keys.size > MAX_KEY_SLOTS) throw BackupError.Corrupt
            val ok = h.kdf == KDF && h.iterations in 1..MAX_ITERATIONS && h.keys.isNotEmpty() && h.keys.all {
                b64(it.salt).isNotEmpty() && b64(it.iv).size == IV_LEN && b64(it.wrapped).size == KEY_LEN + TAG_BITS / 8
            }
            if (ok) h else null
        } catch (e: BackupError) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun unwrapDataKey(header: Header, password: CharArray, recovery: CharArray): ByteArray? {
        for ((type, chars) in listOf("password" to password, "recovery" to recovery)) {
            if (chars.isEmpty()) continue
            for (slot in header.keys.filter { it.type == type }) {
                // Android's PBKDF2 throws IllegalArgumentException for inputs the JVM accepts; treat as "wrong secret".
                val kek = try {
                    deriveKey(chars, b64(slot.salt), header.iterations)
                } catch (e: Exception) {
                    throw BackupError.WrongSecret
                }
                try {
                    return gcm(Cipher.DECRYPT_MODE, kek, b64(slot.iv), null).doFinal(b64(slot.wrapped))
                } catch (e: GeneralSecurityException) {
                    // try the next slot
                } finally {
                    kek.fill(0)
                }
            }
        }
        return null
    }

    private fun readSnapshot(plain: ByteArray): BackupSnapshot {
        val files = unzip(plain)
        try {
            val manifest = json.decodeFromString(BackupManifest.serializer(), files["manifest.json"]?.decodeToString() ?: throw BackupError.Corrupt)
            for (p in parts) {
                val data = files[p.file] ?: throw BackupError.Corrupt
                val expected = manifest.sha256[p.file] ?: throw BackupError.Corrupt
                if (!MessageDigest.isEqual(sha256Hex(data).encodeToByteArray(), expected.encodeToByteArray())) throw BackupError.Corrupt
            }
            if (manifest.schemaVersion > HouseLedgerDatabase.VERSION) {
                throw BackupError.NewerSchema(manifest.schemaVersion, HouseLedgerDatabase.VERSION)
            }
            fun <T> read(name: String): List<T> {
                @Suppress("UNCHECKED_CAST")
                val p = parts.first { it.file == name } as Part<T>
                return json.decodeFromString(p.serializer, files.getValue(name).decodeToString())
            }
            return BackupSnapshot(
                manifest = manifest.copy(sha256 = emptyMap()),
                household = read("household.json"), members = read("members.json"),
                wallets = read("wallets.json"), categories = read("categories.json"), tags = read("tags.json"),
                entryTags = read("entry_tags.json"), entries = read("entries.json"),
                budgets = read("budgets.json"), recurringRules = read("recurring_rules.json"),
            )
        } catch (e: BackupError) {
            throw e
        } catch (e: Exception) {
            throw BackupError.Corrupt
        }
    }

    private fun <T> encodePart(p: Part<T>, s: BackupSnapshot): ByteArray =
        json.encodeToString(p.serializer, p.get(s)).encodeToByteArray()

    private fun wrap(type: String, secret: CharArray, dataKey: ByteArray, iterations: Int): KeySlot {
        val salt = ByteArray(SALT_LEN).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
        val kek = deriveKey(secret, salt, iterations)
        try {
            val wrapped = gcm(Cipher.ENCRYPT_MODE, kek, iv, null).doFinal(dataKey)
            return KeySlot(type, b64(salt), b64(iv), b64(wrapped))
        } finally {
            kek.fill(0)
        }
    }

    private fun deriveKey(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret, salt, iterations, KEY_LEN * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray, aad: ByteArray?): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            if (aad != null) updateAAD(aad)
        }

    private fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in files) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val files = linkedMapOf<String, ByteArray>()
        var total = 0L
        try {
            ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = z.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_PLAINTEXT) throw BackupError.Corrupt
                        buf.write(chunk, 0, n)
                    }
                    files[e.name] = buf.toByteArray()
                }
            }
        } catch (e: java.io.IOException) {
            throw BackupError.Corrupt
        }
        return files
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
    private fun b64(s: String): ByteArray = Base64.getDecoder().decode(s)
}
