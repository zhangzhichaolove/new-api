package peak.chao.newapi

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import peak.chao.newapi.data.*
import peak.chao.newapi.ui.logDescription

class GatewayTest {
    private val user = """{"id":3,"username":"example","quota":500000}"""
    private val site = """{"version":"1","system_name":"Test","server_address":"https://unrelated.invalid"}"""
    private fun ok(data: String) = MockResponse().setBody("""{"success":true,"data":$data}""")
    private fun session(sid: String = "sid-1", token: String = "first", expiry: Long = System.currentTimeMillis()/1000 + 600) =
        ok("""{"user":$user,"session":{"sid":"$sid"},"token_type":"Bearer","access_expires_at":$expiry,"access_token":"$token"}""")
            .addHeader("Set-Cookie", "new_api_refresh=refresh-$token; HttpOnly; Path=/api/user/auth; SameSite=Strict")
    private fun server(mock: MockWebServer) = requireNotNull(Server.parse(mock.url("/tenant/api/").toString(), true))

    @Test fun logDescriptionsSupportStructuredMessagesAndLegacyText() {
        val content = """[{"key":"{{count}} requests by {{name}}","params":{"count":2,"name":"{{count}}"}},{"key":"Done"}]"""
        assertEquals("2 requests by {{count}}\nDone", logDescription(content))
        assertEquals("[legacy] message", logDescription("[legacy] message"))
        assertEquals("", logDescription("[]"))
    }

    @Test fun acceptsOnlyDeploymentRootsAndEncodesQueries() {
        val root = requireNotNull(Server.parse(" https://Gateway.EXAMPLE:8443/v2/api/ ", false))
        assertEquals("https://gateway.example:8443/v2", root.address)
        assertEquals("https://gateway.example:8443/v2/pg/chat/completions", root.url("pg/chat/completions").toString())
        assertEquals("https://gateway.example:8443/v2/api/token/?keyword=a%26b", root.url("api/token/", mapOf("keyword" to "a&b")).toString())
        for (bad in listOf("", "gateway", "http://example.com", "https://", "https://a@b", "https://user:secret@server", "https://a/b?x=1",
            "https://a/b#anchor", "https://a/../b", "https://a/%2E%2e", "https://a/\\b", "https://a:90000", "https:///host", "https://a/api/api", "https://a//api")) {
            assertNull(bad, Server.parse(bad, true))
        }
        assertNull(Server.parse("http://127.0.0.1:3000", false))
        assertThrows(IllegalArgumentException::class.java) { root.url("https://foreign.example") }
        assertThrows(IllegalArgumentException::class.java) { root.url("api/../foreign") }
    }

    @Test fun allRoutesStayWithinChosenDeploymentAndNeverFollowRedirects() = runBlocking {
        MockWebServer().use { other -> MockWebServer().use { source ->
            val first = server(source)
            val second = server(other)
            source.enqueue(ok(site)); source.enqueue(session()); source.enqueue(ok(user))
            source.enqueue(ok("[]")); source.enqueue(ok("[\"a\"]"))
            source.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"reply"}}]}"""))
            CollectionKind.entries.forEach { _ -> source.enqueue(ok("""{"items":[],"total":0}""")) }
            source.enqueue(ok("null")); source.enqueue(ok("null")); source.enqueue(ok("""{"key":"fixture"}""")); source.enqueue(ok("null"))
            source.enqueue(ok("""{"items":[],"total":0}"""))
            source.enqueue(ok("""{"all_subscriptions":[]}""")); source.enqueue(ok("[]")); source.enqueue(ok("\"news\""))
            source.enqueue(MockResponse().setResponseCode(307).addHeader("Location", other.url("/foreign")))
            Gateway(first).use { api ->
                val config = api.status()
                api.login(config, "example", "fixture")
                assertEquals(3L, api.account().id)
                api.usage(123, 456); assertEquals(listOf("a"), api.models())
                assertEquals("reply", api.chat("a", listOf(Message("user", "hello"))))
                CollectionKind.entries.forEach { api.page(it, 1) }
                api.createKey("sample", 42, -1); api.setKeyStatus(7, false)
                assertEquals("sk-fixture", api.fullKey(7)); api.deleteKey(7)
                api.page(CollectionKind.KEYS, 1, mapOf("keyword" to "a&b"))
                api.subscriptions(); api.sessions(); assertEquals("news", api.notice())
                assertEquals(Problem.REDIRECT, (runCatching { api.account() }.exceptionOrNull() as ApiError).problem)
            }
            val paths = listOf("api/status", "api/user/login", "api/user/self", "api/data/self", "api/user/models", "pg/chat/completions") +
                CollectionKind.entries.map { it.route } + listOf("api/token/", "api/token/", "api/token/7/key", "api/token/7",
                    "api/token/search", "api/subscription/self", "api/user/sessions", "api/notice", "api/user/self")
            assertEquals(paths.size, source.requestCount)
            paths.forEachIndexed { i, path ->
                val request = source.takeRequest()
                assertEquals("/tenant/$path", request.requestUrl?.encodedPath)
                assertEquals(if (i < 2 || path == "api/notice") null else "Bearer first", request.getHeader("Authorization"))
                assertNull(request.getHeader("Cookie"))
            }
            assertEquals(0, other.requestCount)
            other.enqueue(ok(site))
            Gateway(second).use { it.status() }
            val anonymous = other.takeRequest()
            assertEquals("/tenant/api/status", anonymous.path)
            assertNull(anonymous.getHeader("Authorization")); assertNull(anonymous.getHeader("Cookie"))
        } }
    }

    @Test fun mfaNeedsAnAvailableSingleUseChallenge() = runBlocking {
        MockWebServer().use { mock ->
            val api = Gateway(server(mock))
            val config = Site.read(JSONObject(site))
            val start = """{"require_verification":true,"flow_token":"challenge","expires_at":4102444800,"methods":[{"method":"2fa","available":true}]}"""
            mock.enqueue(ok(start.replace("4102444800", "1")))
            assertNull(api.login(config, "example", "fixture"))
            assertTrue(runCatching { api.verify("code") }.isFailure)
            mock.enqueue(ok(start)); mock.enqueue(session())
            assertNull(api.login(config, "example", "fixture"))
            assertTrue(runCatching { api.account() }.isFailure)
            assertEquals(3L, api.verify("code").id)
            assertTrue(runCatching { api.verify("code") }.isFailure)
            assertEquals(3, mock.requestCount)
            mock.takeRequest(); mock.takeRequest()
            val verify = mock.takeRequest()
            assertEquals("/tenant/api/user/login/verify", verify.path)
            assertEquals("challenge", JSONObject(verify.body.readUtf8()).getString("flow_token"))
            api.close()
        }
    }

    @Test fun refreshRotatesOnceAndLogoutUsesOnlyLatestCookie() = runBlocking {
        MockWebServer().use { mock ->
            var stored: Renewal? = null
            val api = Gateway(server(mock), { stored = it })
            mock.enqueue(session(expiry = System.currentTimeMillis()/1000 + 20))
            mock.enqueue(session(token = "second")); mock.enqueue(ok(user)); mock.enqueue(ok(user)); mock.enqueue(ok("null"))
            api.login(Site.read(JSONObject(site)), "example", "fixture")
            listOf(async { api.account() }, async { api.account() }).awaitAll()
            assertEquals("refresh-second", stored?.cookie)
            api.logout()
            assertEquals(5, mock.requestCount)
            mock.takeRequest()
            val renew = mock.takeRequest()
            assertEquals("/tenant/api/user/auth/refresh", renew.path)
            assertEquals("new_api_refresh=refresh-first", renew.getHeader("Cookie"))
            assertEquals(server(mock).origin, renew.getHeader("Origin"))
            assertEquals("sid-1", renew.getHeader("X-Auth-Session"))
            repeat(2) { assertEquals("Bearer second", mock.takeRequest().getHeader("Authorization")) }
            assertEquals("new_api_refresh=refresh-second", mock.takeRequest().getHeader("Cookie"))
            assertTrue(runCatching { api.account() }.isFailure)
            api.close()
        }
    }

    @Test fun providerFailureAndServiceUnavailableNeverReplayTheWriteOrClearTheLogin() = runBlocking {
        MockWebServer().use { mock ->
            mock.enqueue(session())
            mock.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"provider refused"}}"""))
            mock.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0").setBody("""{"success":false}"""))
            mock.enqueue(ok(user))
            Gateway(server(mock)).use { api ->
                api.login(Site.read(JSONObject(site)), "example", "fixture")
                val failure = runCatching { api.chat("a", listOf(Message("user", "hello"))) }.exceptionOrNull()
                assertEquals(Problem.REQUEST, (failure as ApiError).problem)
                assertTrue(runCatching { api.createKey("sample", 42, -1) }.isFailure)
                assertEquals(3, mock.requestCount)
                assertEquals(3L, api.account().id)
            }
        }
    }

    @Test fun rejectedWritesAreNeverReplayedAndSidCannotChangeOnRestore() = runBlocking {
        MockWebServer().use { mock ->
            var expired = false
            val api = Gateway(server(mock), expired = { expired = true })
            mock.enqueue(session(sid = "other"))
            assertTrue(runCatching { api.restore(Renewal("sid-1", "fixture")) }.isFailure)
            mock.enqueue(session()); mock.enqueue(MockResponse().setResponseCode(401))
            api.login(Site.read(JSONObject(site)), "example", "fixture")
            assertTrue(runCatching { api.createKey("sample", 50, -1) }.isFailure)
            assertTrue(expired)
            assertEquals(3, mock.requestCount)
            api.close()
        }
    }
}
