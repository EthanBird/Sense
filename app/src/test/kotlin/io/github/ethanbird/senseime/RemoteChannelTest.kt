package io.github.ethanbird.senseime

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class RemoteChannelTest {
    @Test fun targetsHaveNoUrlOrCredentialInjectionAndSessionsAreSeparate() {
        val first = RemoteChannel(UUID.randomUUID().toString(), "一号", 1, "my_bot", "")
        assertNotEquals(first.identity, first.copy(profile = 2).identity)
        for (invalid in listOf("other?text=bad", "a#b/../c", "https://other", "abc")) {
            assertFalse(RemoteChannel.validUsername(invalid))
        }
        val chat = RemoteChannel(UUID.randomUUID().toString(), "飞书", 0, "oc_fixture", "ou_fixture")
        assertTrue(runCatching { chat.copy(target = "oc_other&spoof=true") }.isFailure)
        assertTrue(runCatching { chat.copy(owner = "") }.isFailure)
        assertNotEquals(chat.ref, chat.copy(id = UUID.randomUUID().toString()).ref)
    }
}
