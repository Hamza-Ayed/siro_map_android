package com.siro.maps.styles

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Fetches and caches map styles locally with compact storage
 * and periodic conditional ETag refresh.
 */
internal object SiroStyleLoader {
    private const val CHECK_INTERVAL_MS = 4L * 24L * 60L * 60L * 1000L
    private const val KEYSTORE_ALIAS = "siro_sdk_style_vault_v1"
    private const val IV_LEN = 12
    private val MAGIC = byteArrayOf(0x53, 0x56, 0x30, 0x32) // SV02
    private val executor = Executors.newSingleThreadExecutor()

    fun resolve(context: Context, url: String, onStyle: (String?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val saved = read(app, url)
            if (saved != null && saved.sameUrl) {
                onStyle(saved.body)
                if (System.currentTimeMillis() - saved.checkedAt >= CHECK_INTERVAL_MS) {
                    refreshIfNeeded(app, url, saved)
                }
                return@execute
            }

            val fetched = fetch(app, url, etag = null)
            onStyle(fetched ?: saved?.body)
        }
    }

    private fun refreshIfNeeded(context: Context, url: String, saved: SavedStyle) {
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                if (saved.etag.isNotEmpty()) setRequestProperty("If-None-Match", saved.etag)
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                write(context, url, saved.body, saved.etag)
                conn.disconnect()
                return
            }
            if (code == HttpURLConnection.HTTP_OK) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val etag = conn.getHeaderField("ETag").orEmpty()
                conn.disconnect()
                val json = JSONObject(body)
                if (json.has("layers")) {
                    write(context, url, json.toString(), etag)
                }
            } else {
                conn.disconnect()
            }
        } catch (_: Exception) {
        }
    }

    private fun fetch(context: Context, url: String, etag: String?): String? {
        return try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                if (!etag.isNullOrEmpty()) setRequestProperty("If-None-Match", etag)
            }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val newEtag = conn.getHeaderField("ETag").orEmpty()
            conn.disconnect()
            val json = JSONObject(body)
            if (!json.has("layers")) return null
            val minified = json.toString()
            write(context, url, minified, newEtag)
            minified
        } catch (_: Exception) {
            null
        }
    }

    private fun fileFor(context: Context, url: String): File {
        val base = url.substringBefore("?").let { path ->
            val query = url.substringAfter("?", "")
                .split("&")
                .filter { it.isNotEmpty() && !it.startsWith("v=") }
                .joinToString("&")
            if (query.isEmpty()) path else "$path?$query"
        }
        return File(File(context.filesDir, "siro_styles"), "${fnv1a(base)}.style")
    }

    private fun read(context: Context, url: String): SavedStyle? {
        return try {
            val bytes = fileFor(context, url).readBytes()
            val split = bytes.indexOf('\n'.code.toByte())
            if (split < 0) return null
            val header = String(bytes, 0, split, Charsets.UTF_8).split("|")
            val urlHash = header.getOrNull(0).orEmpty()
            val checkedAt = header.getOrNull(1)?.toLongOrNull() ?: 0L
            val etag = header.getOrNull(2).orEmpty()
            val payload = bytes.copyOfRange(split + 1, bytes.size)
            if (payload.size <= MAGIC.size + IV_LEN || !payload.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                return null
            }
            val gz = decrypt(payload.copyOfRange(MAGIC.size, payload.size))
            val body = gunzip(gz)
            SavedStyle(body, urlHash == fnv1a(url), checkedAt, etag)
        } catch (_: Exception) {
            null
        }
    }

    private fun write(context: Context, url: String, body: String, etag: String) {
        try {
            val file = fileFor(context, url)
            file.parentFile?.mkdirs()
            val safeEtag = etag.replace("\n", "").replace("|", "")
            val header = "${fnv1a(url)}|${System.currentTimeMillis()}|$safeEtag\n".toByteArray(Charsets.UTF_8)
            val sealed = encrypt(gzip(body.toByteArray(Charsets.UTF_8)))
            val part = File("${file.path}.part")
            ByteArrayOutputStream(header.size + MAGIC.size + sealed.size).use { out ->
                out.write(header)
                out.write(MAGIC)
                out.write(sealed)
                part.writeBytes(out.toByteArray())
            }
            part.renameTo(file)
        } catch (_: Exception) {
        }
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun gunzip(data: ByteArray): String =
        GZIPInputStream(ByteArrayInputStream(data)).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val enc = cipher.doFinal(plain)
        return ByteArray(iv.size + enc.size).apply {
            System.arraycopy(iv, 0, this, 0, iv.size)
            System.arraycopy(enc, 0, this, iv.size, enc.size)
        }
    }

    private fun decrypt(blob: ByteArray): ByteArray {
        val iv = blob.copyOfRange(0, IV_LEN)
        val ciphertext = blob.copyOfRange(IV_LEN, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun fnv1a(value: String): String {
        var hash = 0x811c9dc5.toInt()
        for (c in value) {
            hash = (hash xor c.code) * 0x01000193
        }
        return (hash.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
    }

    private data class SavedStyle(
        val body: String,
        val sameUrl: Boolean,
        val checkedAt: Long,
        val etag: String,
    )
}
