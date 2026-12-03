package io.github.mangi.eta.ui.components.chat

import java.net.InetAddress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatRemoteImageLoaderTest {
    @Test
    fun publicPreviewsRequireHttpsAndRejectLocalOrAuthenticatedUrls() {
        assertNotNull(ChatRemoteImageLoader.publicUrl("https://images.example.com/example.png"))
        listOf(
            "http://images.example.com/example.png",
            "https://images.example.com:8443/example.png",
            "https://name:pass@images.example.com/example.png",
            "https://127.0.0.1/example.png",
            "https://image.local./example.png",
            "https://image.localhost./example.png",
        ).forEach { assertNull(it, ChatRemoteImageLoader.publicUrl(it)) }
    }

    @Test
    fun publicPreviewsOnlyConnectToPublicDnsResults() {
        listOf("127.0.0.1", "192.168.0.1", "169.254.1.1", "100.64.0.1", "198.18.0.1", "fd00::1", "fe80::1")
            .forEach { assertFalse(it, ChatRemoteImageLoader.isPublicPreviewAddress(InetAddress.getByName(it))) }
        assertTrue(ChatRemoteImageLoader.isPublicPreviewAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(ChatRemoteImageLoader.isPublicPreviewAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }
}
