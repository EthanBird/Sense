package io.github.ethanbird.senseime.brain.runtime

import io.github.ethanbird.senseime.brain.api.ActionSkillAuthMode
import org.junit.Assert.*
import org.junit.Test

class TypingAgentTest {
    @Test fun staleStopCannotCancelAnotherRun() {
        val command = AgentHubIpcCommand.Stop("cmd", "run-a", 13)
        assertEquals(command, AgentHubIpcProtocol.decodeCommand(AgentHubIpcProtocol.encodeCommand(command)))
        val live = AgentHubProjection(requestId = "run-a", generation = 13, running = true)
        assertTrue(command.matches(live))
        assertFalse(command.matches(live.copy(generation = 14)))
        assertFalse(command.matches(live.copy(requestId = "run-b")))
        assertFalse(command.matches(live.copy(running = false)))
    }

    @Test fun apiMappingWithCredentialsAndNoModel() {
        val item = ApiShortcut("api-00000000-0000-0000-0000-000000000001", "示例", 'g',
            "https://example.invalid/quote", "data.0.price", "金价 {值}", ActionSkillAuthMode.BEARER)
        var calls = 0
        val secret = "fixture-key".toCharArray()
        val result = ActionCredentialMaterial(item.credential()!!, secret).use { material ->
            item.request("r", material) { url, headers ->
                calls++
                assertEquals(item.url, url)
                assertEquals("Bearer fixture-key", headers["Authorization"])
                """{"data":[{"price":123.45}]}"""
            }
        }
        assertEquals(1, calls)
        assertTrue(secret.all { it.code == 0 })
        assertEquals("金价 123.45", result.insertText)
        assertEquals("", result.rawPayload)
        assertEquals(item, ApiShortcut.from(item.json()))
        assertTrue(runCatching { item.copy(url = "http://example.invalid/") }.isFailure)
        assertTrue(runCatching { item.copy(url = "https://user:pass@example.invalid/") }.isFailure)
        assertTrue(runCatching { item.extract("""{"data":[]}""") }.isFailure)
    }

    @Test fun discoveryIsBoundedAndOnlyReturnsSelectablePathsNotTheirValues() {
        val item = ApiShortcut("api-00000000-0000-0000-0000-000000000010", "报价", 'p',
            "https://example.invalid/quote", "last", "{值}", ActionSkillAuthMode.NONE)
        val paths = item.discover(null) { _, _ ->
            """{"last":123,"nested":[{"value":"private-result"}],"a.b":10,"unused":null}"""
        }
        assertEquals(setOf("last", "nested.0.value"), paths.toSet())
        assertFalse(paths.any { "private-result" in it })
        val wide = item.discover(null) { _, _ ->
            (0 until 200).joinToString(",", "{", "}") { n -> "\"" + n + "\":1" }
        }
        assertEquals(40, wide.size)
    }

    @Test fun mosaicIsQuantizedHasFixedTransportBudgetAndSkipsBlankPages() {
        val pixels = IntArray(BrowserMosaic.WIDTH * BrowserMosaic.HEIGHT) { 0xffffffff.toInt() }
        assertTrue(BrowserMosaic.pack(pixels) == null)
        pixels[0] = 0xff000000.toInt()
        pixels[1] = 0xffff0000.toInt()
        pixels[2] = 0xff00ff00.toInt()
        pixels[3] = 0xff0000ff.toInt()
        val payload = requireNotNull(BrowserMosaic.pack(pixels))
        assertTrue(payload.startsWith("m1:AwMD_"))
        assertEquals(339, payload.toByteArray().size)
        val step = AgentHubToolStep("s", "call", "browser_use", "浏览器", "执行中", AgentHubToolState.RUNNING,
            liveText = "example.invalid", pageLayout = payload)
        val encoded = AgentHubProjectionCodec.encode(AgentHubProjection(tools = listOf(step)))
        assertEquals(step, AgentHubProjectionCodec.decode(encoded).tools.single())
    }

    @Test fun previewKeepsTailAndMasksCredentials() {
        val frames = mutableListOf<String>()
        val stream = ToolOutputTail { frames.add(it) }
        val sample = "start\nAuthorization: Bearer example\nworking\nend".encodeToByteArray()
        stream.append(sample, sample.size)
        stream.finish()
        assertTrue(frames.last().endsWith("end"))
        assertFalse(frames.any { it.contains("example") })
        val step = AgentHubToolStep("s", "call", "browser_use", "浏览器", "执行中", AgentHubToolState.RUNNING,
            liveText = "example.invalid", pageLayout = "0,0,54,10")
        val encoded = AgentHubProjectionCodec.encode(AgentHubProjection(tools = listOf(step)))
        assertEquals(step, AgentHubProjectionCodec.decode(encoded).tools.single())
    }
}
