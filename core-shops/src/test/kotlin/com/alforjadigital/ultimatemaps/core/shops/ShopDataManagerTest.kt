package com.alforjadigital.ultimatemaps.core.shops

import com.alforjadigital.ultimatemaps.core.cameras.BoundedHttp
import com.alforjadigital.ultimatemaps.core.cameras.CAMERA_DATA_PURPOSE
import com.alforjadigital.ultimatemaps.core.net.AllowedEndpoint
import com.alforjadigital.ultimatemaps.core.net.DefaultNetworkPolicy
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShopDataManagerTest {
    private val bytes = javaClass.getResourceAsStream("/shops/sample.bin")!!.readBytes()
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { s ->
        s.createContext("/") { ex ->
            asked += ex.requestURI.toString()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.write(bytes)
            ex.close()
        }
        s.start()
    }
    private val dir = Files.createTempDirectory("shops").toFile()
    private val switch = MutableStateFlow(true)
    private var sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun manager(): ShopDataManager {
        val policy = DefaultNetworkPolicy(listOf(AllowedEndpoint("127.0.0.1", CAMERA_DATA_PURPOSE, enabled = true)))
        return ShopDataManager(
            object : ShopSettings { override val enabled = switch }, policy,
            { ShopAsset("http://127.0.0.1:${server.address.port}/shops-es.bin", bytes.size.toLong(), sha) }, dir,
            BoundedHttp(policy, CAMERA_DATA_PURPOSE, allowInsecure = true, maxBytes = ShopFile.MAX_BYTES.toLong()), CoroutineScope(Dispatchers.Unconfined),
        )
    }

    @AfterTest fun close() = server.stop(0)

    @Test fun `starting connects to nothing and the file comes once with the catalog`() = runBlocking {
        val m = manager().also { it.start() }
        assertEquals(emptyList(), asked.toList())
        assertTrue(m.refresh())
        assertFalse(m.refresh(), "the same file is not downloaded again")
        assertEquals(listOf("/shops-es.bin"), asked.toList())
        assertEquals(3, m.data.value.size)
        val again = manager().also { it.start() }
        assertEquals(3, again.data.value.size, "read from the phone after a restart")
        assertFalse(again.refresh())
        assertEquals(1, asked.size)
    }

    @Test fun `switched off it neither downloads nor shows`() = runBlocking {
        val m = manager().also { it.start() }
        m.refresh()
        switch.value = false
        assertEquals(0, m.data.value.size)
        assertFalse(m.refresh())
        switch.value = true
        assertEquals(3, m.data.value.size)
        assertEquals(1, asked.size)
    }

    @Test fun `a file that is not the one of the catalog is refused`() = runBlocking {
        sha = "0".repeat(64)
        val m = manager()
        assertFalse(m.refresh())
        assertEquals(0, m.data.value.size)
    }
}
