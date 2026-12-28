package com.alforjadigital.ultimatemaps.core.shops

import com.alforjadigital.ultimatemaps.core.cameras.BoundedHttp
import com.alforjadigital.ultimatemaps.core.cameras.CAMERA_DATA_PURPOSE
import com.alforjadigital.ultimatemaps.core.cameras.DownloadException
import com.alforjadigital.ultimatemaps.core.net.NetworkPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** A catalog entry for the shop file: where it is, how big, and its SHA-256 (lowercase hex). */
data class ShopAsset(val url: String, val sizeBytes: Long, val sha256: String)

/** The switch (on by default). */
interface ShopSettings {
    val enabled: StateFlow<Boolean>
}

/**
 * Keeps the file with the hours of the chains. It never starts a connection by its own initiative: [onCatalog] is called when
 * the app has just read the catalog of maps for another reason, and only then the file that the catalog names is downloaded,
 * once per change, from the same server. The request has no query and carries no position. Any failure keeps the data there was.
 */
class ShopDataManager(
    private val settings: ShopSettings,
    policy: NetworkPolicy,
    /** The catalog's shop file, or null when the catalog is not loaded or does not list one. */
    private val asset: () -> ShopAsset?,
    private val cacheDir: File,
    private val http: BoundedHttp = BoundedHttp(policy, CAMERA_DATA_PURPOSE, maxBytes = ShopFile.MAX_BYTES.toLong()),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val current = MutableStateFlow(ShopDataset.EMPTY)

    /** What the app knows now; empty while the switch is off or nothing was downloaded. */
    val data: StateFlow<ShopDataset> get() = current

    private val lock = Mutex()
    private val dataFile get() = File(cacheDir, "shops-es.bin")
    private val shaFile get() = File(cacheDir, "shops-es.bin.sha256")

    /** Reads the cached file and follows the switch: no connection. */
    fun start() {
        scope.launch {
            settings.enabled.collect { on -> lock.withLock { current.value = if (on) readCache() ?: ShopDataset.EMPTY else ShopDataset.EMPTY } }
        }
    }

    fun onCatalog() {
        scope.launch { refresh() }
    }

    /** Downloads the file of the catalog when it is not the one already here. Returns whether the data changed. */
    suspend fun refresh(): Boolean = lock.withLock {
        val a = asset()
        if (!settings.enabled.value || a == null || a.sizeBytes !in 1..ShopFile.MAX_BYTES) return false
        val cached = runCatching { shaFile.readText().trim() }.getOrNull()
        if (current.value.size > 0 && cached.equals(a.sha256, ignoreCase = true)) return false
        try {
            val bytes = http.get(a.url, "application/octet-stream") { it.readBytes() }
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (!sha.equals(a.sha256, ignoreCase = true)) return false
            val parsed = ShopFile.parse(bytes)
            write(bytes, sha)
            current.value = parsed
            true
        } catch (_: DownloadException) {
            false
        } catch (_: IOException) {
            false
        }
    }

    private fun readCache(): ShopDataset? = try {
        dataFile.takeIf { it.isFile && it.length() <= ShopFile.MAX_BYTES }?.let { ShopFile.parse(it.readBytes()) }
    } catch (_: IOException) {
        null
    }

    private fun write(bytes: ByteArray, sha: String) {
        cacheDir.mkdirs()
        val tmp = File(cacheDir, "shops-es.bin.tmp")
        tmp.writeBytes(bytes)
        try {
            Files.move(tmp.toPath(), dataFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        shaFile.writeText(sha)
    }
}
