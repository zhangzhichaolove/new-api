package peak.chao.newapi

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import peak.chao.newapi.data.*
import peak.chao.newapi.ui.exportCells
import peak.chao.newapi.ui.priceDraft
import peak.chao.newapi.ui.validDocument

class ManagementTest {
    private val root = """{"id":1,"username":"root","role":100}"""
    private val user = """{"id":9,"username":"reader","role":1}"""
    private val staff = """{"id":7,"username":"staff","role":10,"permissions":{"admin_permissions":{"channel":{"read":true,"operate":true,"write":false}}}}"""
    private fun site(header: Any = "", sidebar: Any = "") = Site.read(JSONObject().put("version", "1").put("system_name", "Fixture")
        .put("HeaderNavModules", header).put("SidebarModulesAdmin", sidebar))
    private fun ok(data: String = "null") = MockResponse().setBody("""{"success":true,"data":$data}""")
    private fun runAs(identity: String = root, block: suspend (Gateway, MockWebServer) -> Unit) = runBlocking {
        MockWebServer().use { mock ->
            val server = requireNotNull(Server.parse(mock.url("/tenant/api/").toString(), true))
            Gateway(server).use { api ->
                mock.enqueue(ok("""{"user":$identity,"session":{"sid":"test"},"token_type":"Bearer","access_expires_at":${System.currentTimeMillis()/1000+300},"access_token":"fixture"}""")
                    .addHeader("Set-Cookie", "new_api_refresh=test; HttpOnly; Path=/tenant/api/user/auth; SameSite=Strict"))
                api.login(site(), "fixture", "fixture")
                mock.takeRequest()
                block(api, mock)
            }
        }
    }

    @Test fun menuFollowsHeaderSidebarAndExplicitGrants() {
        val read = Account(JSONObject(user)); val admin = Account(JSONObject(staff)); val owner = Account(JSONObject(root))
        val status = site("""{"pricing":"0","modelMonitor":{"enabled":1,"adminOnly":"true"}}""")
        assertFalse(status.navigation.visible("pricing", owner))
        assertFalse(status.navigation.visible("modelMonitor", admin))
        assertTrue(status.navigation.visible("modelMonitor", owner))
        assertFalse(site(JSONObject().put("modelMonitor", false)).navigation.visible("modelMonitor", read))
        assertTrue(site("{bad").navigation.visible("pricing", read))
        assertTrue(Area.entries.none { it.allowed(site(), read) })
        assertTrue(Area.CHANNELS.allowed(status, admin))
        assertFalse(Area.CHANNELS.allowed(site(sidebar = """{"admin":{"channel":false}}"""), owner))
        assertFalse(Area.AUDIT.allowed(status, admin))
        assertFalse(Area.OPTIONS.allowed(status, admin))
        assertTrue(Area.PRICES.allowed(status, owner))
    }

    @Test fun ordinaryAccountCannotReachAdminOrDisabledPages() = runAs(user) { api, mock ->
        val status = site("""{"pricing":false,"modelMonitor":{"adminOnly":true}}""")
        mock.enqueue(ok())
        for (area in Area.entries) {
            val error = runCatching { Management(api, status, area).page(1, "") }.exceptionOrNull()
            assertEquals(area.name, Problem.PERMISSION, (error as ApiError).problem)
        }
        assertEquals(Problem.PERMISSION, (runCatching { api.catalog(status) }.exceptionOrNull() as ApiError).problem)
        assertEquals(Problem.PERMISSION, (runCatching { api.monitor(status) }.exceptionOrNull() as ApiError).problem)
        assertEquals(1, mock.requestCount)
    }

    @Test fun pricingEnvelopeUsesGroupFiltersAndServerOrder() = runAs(user) { api, mock ->
        mock.enqueue(MockResponse().setBody("""{"success":true,"vendors":[{"id":5,"name":"Provider"}],"group_ratio":{"vip":0.75},
            "data":[{"model_name":"a","enable_groups":["default"]},{"model_name":"b","enable_groups":["vip"],"vendor_id":5}],
            "model_order":{"requests":["b","a"]}}"""))
        mock.enqueue(ok("""{"summary":{"total_models":1},"models":[{"model_name":"b","status":"healthy"}]}"""))
        val market = api.catalog(site())
        assertEquals(listOf("b", "a"), market.results("", "", "requests").map { it.text("model_name") })
        assertEquals("b", market.results("provider", "vip", "recommended").single().text("model_name"))
        assertTrue(market.results("provider", "default", "recommended").isEmpty())
        assertEquals(1, api.monitor(site()).getJSONArray("models").length())
        for (path in listOf("pricing", "monitor/stats")) {
            val request = mock.takeRequest()
            assertEquals("/tenant/api/$path", request.path)
            assertEquals("Bearer fixture", request.getHeader("Authorization"))
        }
    }

    @Test fun channelSearchAndStatusRespectRoleAndNeverReplayAWritingRequest() = runAs(staff) { api, mock ->
        val manager = Management(api, site(), Area.CHANNELS)
        mock.enqueue(ok("""{"items":[{"id":11,"status":1,"key":"hidden"}],"total":23}"""))
        val row = manager.page(2, "a&b").items.single()
        assertFalse(row.has("key"))
        val url = mock.takeRequest().requestUrl!!
        assertEquals("/tenant/api/channel/search", url.encodedPath)
        assertEquals("a&b", url.queryParameter("keyword"))
        assertEquals("2", url.queryParameter("p"))
        mock.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0").setBody("""{"success":false}"""))
        mock.enqueue(ok())
        assertTrue(runCatching { manager.toggle(row) }.isFailure)
        val toggle = mock.takeRequest()
        assertEquals("POST", toggle.method)
        assertEquals("/tenant/api/channel/11/status", toggle.path)
        assertEquals(2, JSONObject(toggle.body.readUtf8()).getInt("status"))
        assertEquals(Problem.PERMISSION, (runCatching { manager.delete(row) }.exceptionOrNull() as ApiError).problem)
        assertEquals(Problem.PERMISSION, (runCatching { manager.save(row, JSONObject()) }.exceptionOrNull() as ApiError).problem)
        assertEquals(3, mock.requestCount)
    }

    @Test fun updateKeepsChannelSecretsAndUsesNonDestructiveModelStatus() = runAs { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        val fields = JSONObject("""{"name":"ch","type":1,"base_url":"https://example.test","models":"chat","key":"new"}""")
        repeat(3) { mock.enqueue(ok()) }
        channels.save(null, fields)
        val created = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals("single", created.getString("mode"))
        assertEquals("new", created.getJSONObject("channel").getString("key"))
        val row = fields.put("id", 4).put("key", "").put("status", 1)
        channels.save(row, row)
        val update = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals(4, update.getInt("id"))
        for (key in listOf("status", "key", "base_url")) assertFalse(update.has(key))
        Management(api, site(), Area.MODELS).toggle(row)
        val request = mock.takeRequest()
        assertEquals("/tenant/api/models/?status_only=true", request.path)
        assertEquals(0, JSONObject(request.body.readUtf8()).getInt("status"))
    }

    @Test fun pricingPreservesZeroAndPluginOverridesAndRejectsStaleWrites() = runAs { api, mock ->
        val manager = Management(api, site(), Area.PRICES)
        val entry = JSONObject("""{"model_name":"chat/a","version":"v2","configured":{"billing_setting.plugin_billing_expr":{"p":"fixed(1)"}}}""")
        val base = entry.getJSONObject("configured")
        for (bad in listOf("", "NaN", "-1", "Infinity", "1e-999")) assertNull(priceDraft(1, mapOf("ModelPrice" to bad), base))
        val draft = requireNotNull(priceDraft(0, mapOf("ModelRatio" to "0", "CompletionRatio" to ""), base))
        assertFalse(draft.has("CompletionRatio"))
        assertEquals(0.0, draft.getDouble("ModelRatio"), 0.0)
        assertEquals("fixed(1)", draft.getJSONObject("billing_setting.plugin_billing_expr").getString("p"))
        mock.enqueue(ok("""{"effective":{"ModelRatio":0}}"""))
        mock.enqueue(MockResponse().setResponseCode(409).setBody("""{"success":false,"message":"conflict"}"""))
        assertEquals(0, manager.preview("chat/a", draft).getInt("ModelRatio"))
        assertEquals("/tenant/api/option/model_pricing/preview", mock.takeRequest().path)
        val error = runCatching { manager.changePrice(entry, draft, false) }.exceptionOrNull() as ApiError
        assertEquals("conflict", error.detail)
        val request = mock.takeRequest()
        assertEquals("PATCH", request.method)
        val patch = JSONObject(request.body.readUtf8()).getJSONArray("changes").getJSONObject(0)
        assertEquals("v2", patch.getString("expected_version"))
        assertEquals("chat/a", patch.getString("model_name"))
    }

    @Test fun optionAndUserEditsNeverSubmitCredentialsOrPermissions() = runAs { api, mock ->
        val options = Management(api, site(), Area.OPTIONS)
        for (key in listOf("ModelRatio", "billing_setting.billing_expr", "SMTPPassword", "PasskeyDomains", "OAuthSecret")) {
            assertFalse(editableOption(key))
        }
        assertFalse(validDocument("{} garbage"))
        assertTrue(validDocument("{\"enabled\":false}"))
        mock.enqueue(ok()); mock.enqueue(ok())
        options.updateOption("HeaderNavModules", "{\"pricing\":false}")
        assertEquals("/tenant/api/option/", mock.takeRequest().path)
        val row = JSONObject(user).put("group", "vip").put("display_name", "Alice").put("remark", "").put("password", "secret").put("admin_permissions", JSONObject())
        Management(api, site(), Area.USERS).save(row, row)
        val payload = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals(setOf("id", "group", "username", "display_name", "remark"), payload.keys().asSequence().toSet())
    }

    @Test fun privilegedOperationsRequireFreshActionBoundProof() = runAs { api, mock ->
        val users = Management(api, site(), Area.USERS)
        val change = UserOperation(9, "disable")
        mock.enqueue(ok("""{"scope":"admin.user.manage","methods":[{"method":"2fa","available":true},{"method":"password","available":false}]}"""))
        val methods = users.verification(change)
        assertEquals(listOf("2fa"), methods.methods)
        assertEquals("/tenant/api/verify/methods?scope=admin.user.manage", mock.takeRequest().path)
        val future = System.currentTimeMillis()/1000 + 100
        for ((scope, method, expires) in listOf(Triple("admin.user.delete", "2fa", future), Triple(change.scope, "password", future), Triple(change.scope, "2fa", 1L))) {
            mock.enqueue(ok("""{"scope":"$scope","method":"$method","proof_token":"invalid","expires_at":$expires}"""))
            assertTrue(runCatching { users.verifyAndExecute(change, methods, "2fa", "000000") }.isFailure)
            assertEquals("/tenant/api/verify", mock.takeRequest().path)
        }
        mock.enqueue(ok("""{"scope":"admin.user.manage","method":"2fa","proof_token":"once","expires_at":$future}"""))
        mock.enqueue(MockResponse().setResponseCode(403))
        assertTrue(runCatching { users.verifyAndExecute(change, methods, "2fa", "000000") }.isFailure)
        val verify = mock.takeRequest()
        assertNull(verify.getHeader("X-Security-Proof"))
        val context = JSONObject(verify.body.readUtf8()).getJSONObject("context")
        assertEquals(9, context.getInt("user_id")); assertEquals("disable", context.getString("action"))
        val write = mock.takeRequest()
        assertEquals("/tenant/api/user/manage", write.path)
        assertEquals("once", write.getHeader("X-Security-Proof"))
        assertEquals(7, mock.requestCount)
    }
    @Test fun operationalGetIsNeverReplayedAndKeyPreviewsAreNotExposed() = runAs(staff) { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        val row = JSONObject().put("id", 5)
        mock.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0").setBody("{}"))
        mock.enqueue(ok("""{"keys":[{"index":0,"status":1,"key_preview":"not-for-display"}],"total":1}"""))
        assertTrue(runCatching { channels.channelTest(row, "a/b", true) }.isFailure)
        val test = mock.takeRequest()
        assertEquals("/tenant/api/channel/test/5", test.requestUrl!!.encodedPath)
        assertEquals("a/b", test.requestUrl!!.queryParameter("model"))
        assertEquals(2, mock.requestCount)
        val key = channels.channelKeys(row, 1).items.single()
        assertFalse(key.has("key_preview"))
        assertEquals(0, key.getInt("index"))
        assertEquals("get_key_status", JSONObject(mock.takeRequest().body.readUtf8()).getString("action"))
        assertEquals(Problem.PERMISSION, (runCatching { channels.changeKey(row, 0, "delete_key") }.exceptionOrNull() as ApiError).problem)
        assertEquals(Problem.PERMISSION, (runCatching { channels.batch(setOf(5), "tag", "a") }.exceptionOrNull() as ApiError).problem)
        assertEquals(3, mock.requestCount)
    }

    @Test fun batchAndPriorityUseExplicitSelectionAndPreviewRevision() = runAs { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        mock.enqueue(ok("1"))
        assertEquals(1, channels.batch(setOf(1L, 5L), "disable"))
        val batch = mock.takeRequest()
        assertEquals("/tenant/api/channel/status/batch", batch.path)
        val body = JSONObject(batch.body.readUtf8())
        assertEquals(2, body.getInt("status"))
        assertEquals("[1,5]", body.getJSONArray("ids").toString())
        mock.enqueue(ok("""{"revision":"before"}"""))
        mock.enqueue(ok("""{"revision":"after","changes":[{"id":5,"priority":3}]}"""))
        val preview = channels.reorder(5, 1, "before")
        assertEquals("/tenant/api/channel/priority/order", mock.takeRequest().path)
        assertTrue(JSONObject(mock.takeRequest().body.readUtf8()).getBoolean("preview"))
        mock.enqueue(ok("{}"))
        channels.reorder(5, 1, "before", preview.getString("expected_revision"))
        val commit = JSONObject(mock.takeRequest().body.readUtf8())
        assertFalse(commit.getBoolean("preview")); assertEquals("before", commit.getString("revision"))
        assertEquals(1, commit.getInt("target_id"))
    }

    @Test fun syncCarriesOnlySelectedFieldsAndBothVersions() = runAs { api, mock ->
        val models = Management(api, site(), Area.MODELS)
        mock.enqueue(ok("""{"source":{"version":"snapshot","locale":"zh"},"candidates":[
            {"kind":"update","model_name":"test/a","record_version":"r5","fields":[{"field":"tags"},{"field":"icon"}]},
            {"kind":"blocked","model_name":"blocked","fields":[]}] }"""))
        val preview = models.syncPreview("zh")
        assertEquals(1, preview.candidates.size)
        assertEquals("/tenant/api/models/sync_upstream/preview?locale=zh", mock.takeRequest().path)
        for (bad in listOf(mapOf("blocked" to setOf("tags")), mapOf("test/a" to setOf("model_name")))) {
            assertTrue(runCatching { models.syncModels(preview, bad) }.isFailure)
        }
        mock.enqueue(ok("{}"))
        models.syncModels(preview, mapOf("test/a" to setOf("tags")))
        val request = mock.takeRequest()
        assertEquals("/tenant/api/models/sync_upstream", request.path)
        val payload = JSONObject(request.body.readUtf8())
        assertEquals("snapshot", payload.getString("source_version"))
        val change = payload.getJSONArray("selections").getJSONObject(0)
        assertEquals("r5", change.getString("record_version"))
        assertEquals("[\"tags\"]", change.getJSONArray("fields").toString())
        mock.enqueue(ok("{}"))
        models.batch(setOf(1), "delete")
        val removal = JSONObject(mock.takeRequest().body.readUtf8())
        assertFalse(removal.getBoolean("remove_from_channels")); assertFalse(removal.getBoolean("remove_pricing"))
    }

    @Test fun adminProofIsBoundToTargetAndNeverSentToUnrelatedRoutes() = runAs { api, mock ->
        val users = Management(api, site(), Area.USERS)
        val methods = VerificationMethods(listOf("2fa"), false)
        val op = UserOperation(9, "reset_passkey")
        val expires = System.currentTimeMillis() / 1000 + 30
        mock.enqueue(ok("""{"scope":"admin.user.passkey.reset","method":"2fa","proof_token":"once","expires_at":$expires}"""))
        mock.enqueue(ok())
        users.verifyAndExecute(op, methods, "2fa", "123456")
        val verify = mock.takeRequest()
        assertEquals("/tenant/api/verify", verify.path)
        assertEquals("{\"user_id\":9}", JSONObject(verify.body.readUtf8()).getJSONObject("context").toString())
        val write = mock.takeRequest()
        assertEquals("DELETE", write.method)
        assertEquals("/tenant/api/user/9/reset_passkey", write.path)
        assertEquals("once", write.getHeader("X-Security-Proof"))
        assertTrue(runCatching { api.authorized("api/user/self", "GET", proof = "never") }.isFailure)
        assertTrue(runCatching { users.verification(UserOperation(1, "disable")) }.isFailure)
        assertTrue(runCatching { UserOperation(9, "unbind", binding = "../self") }.isFailure)
        assertEquals(3, mock.requestCount)
    }

    @Test fun unsupportedStepUpDoesNotLogOutPersonalToken() = runAs { api, mock ->
        mock.enqueue(ok(root)); api.personalLogin("fixture-personal-token"); mock.takeRequest()
        mock.enqueue(MockResponse().setResponseCode(401))
        val users = Management(api, site(), Area.USERS)
        val error = runCatching { users.verification(UserOperation(9, "disable")) }.exceptionOrNull() as ApiError
        assertEquals(Problem.PERMISSION, error.problem)
        assertEquals("Bearer fixture-personal-token", mock.takeRequest().getHeader("Authorization"))
        mock.enqueue(ok(root)); assertTrue(api.account().root)
    }

    @Test fun permissionRefreshRejectsWritesAfterDowngrade() = runAs { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        mock.enqueue(ok("""{"id":1,"username":"member","role":1}"""))
        assertFalse(api.account().admin)
        val error = runCatching { channels.copyChannel(JSONObject().put("id", 7)) }.exceptionOrNull() as ApiError
        assertEquals(Problem.PERMISSION, error.problem)
        assertEquals(2, mock.requestCount)
    }

    @Test fun settingsCheckForConflictAndUsePolicyEndpoint() = runAs { api, mock ->
        val manager = Management(api, site(), Area.OPTIONS)
        mock.enqueue(ok("""[{"key":"RetryTimes","value":"2"}]"""))
        val stale = runCatching { manager.updateOption("RetryTimes", "0", "1") }.exceptionOrNull() as ApiError
        assertEquals(Problem.CONFLICT, stale.problem)
        assertEquals("GET", mock.takeRequest().method)
        mock.enqueue(ok("""[{"key":"RetryTimes","value":"2"}]""")); mock.enqueue(ok())
        manager.updateOption("RetryTimes", "0", "2"); mock.takeRequest()
        val patch = mock.takeRequest()
        assertEquals("PATCH", patch.method); assertEquals("/tenant/api/option/request_policy", patch.path)
        assertEquals("0", JSONObject(patch.body.readUtf8()).getJSONObject("options").getString("RetryTimes"))
    }

    @Test fun processingEditsPreserveHiddenConfigAndRejectStaleRows() = runAs { api, mock ->
        val manager = Management(api, site(), Area.PROCESSING)
        val instances = """{"instances":[{"id":"first","name":"One","config":{"private":"preserve"}},{"id":"second","name":"Two","config":{}}]}"""
        mock.enqueue(ok(instances))
        val row = manager.page(1, "").items.first()
        assertFalse(row.has("config")); mock.takeRequest()
        mock.enqueue(ok(instances.replace("One", "Changed")))
        val conflict = runCatching { manager.changeInstance(row, null) }.exceptionOrNull() as ApiError
        assertEquals(Problem.CONFLICT, conflict.problem); mock.takeRequest()
        mock.enqueue(ok(instances)); mock.enqueue(ok())
        manager.changeInstance(row, null, 1); mock.takeRequest()
        val request = mock.takeRequest()
        val fields = JSONObject(request.body.readUtf8()).getJSONArray("instances")
        assertEquals("PUT", request.method)
        assertEquals("second", fields.getJSONObject(0).getString("id"))
        assertEquals("preserve", fields.getJSONObject(1).getJSONObject("config").getString("private"))
    }

    @Test fun freshServerCanSaveNavigationBeforeOptionKeysExist() = runAs { api, mock ->
        val manager = Management(api, site(), Area.OPTIONS)
        mock.enqueue(ok("[]")); mock.enqueue(ok("[]")); mock.enqueue(ok())
        val initial = manager.page(1, "", "site").items
        assertEquals(listOf("HeaderNavModules", "SidebarModulesAdmin"), initial.map { it.text("key") })
        val saved = """{"pricing":{"enabled":false},"modelMonitor":{"enabled":true}}"""
        manager.updateOption("HeaderNavModules", saved, initial.first().getString("value"))
        assertEquals("GET", mock.takeRequest().method); assertEquals("GET", mock.takeRequest().method)
        val request = mock.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals(saved, JSONObject(request.body.readUtf8()).getString("value"))
        mock.enqueue(ok(JSONObject().put("key", "HeaderNavModules").put("value", saved).let { "[$it]" }))
        val result = manager.page(1, "HeaderNav").items.single()
        assertEquals(saved, result.getString("value"))
    }

    @Test fun fleetToolsUseSeparatePermissionsAndRejectSideEffectRetries() = runAs(staff) { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        val row = JSONObject().put("id", 7)
        assertTrue(runCatching { channels.channelFleet("disabled") }.isFailure)
        assertTrue(runCatching { channels.channelFleet("apply_all") }.isFailure)
        assertTrue(runCatching { channels.changeKey(row, null, "delete_disabled_keys") }.isFailure)
        assertTrue(runCatching { channels.changeTag("blue", "edit", mapOf("weight" to "2")) }.isFailure)
        assertTrue(runCatching { channels.verification(ChannelKeyRead(7)) }.isFailure)
        assertTrue(runCatching { Management(api, site(), Area.OAUTH).page(1, "") }.isFailure)
        assertEquals(1, mock.requestCount)
        mock.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0").setBody("{}"))
        mock.enqueue(ok("""{"task_id":"balance","status":"pending"}"""))
        assertTrue(runCatching { channels.channelFleet("test") }.isFailure)
        assertEquals("/tenant/api/channel/test", mock.takeRequest().path)
        assertEquals(2, mock.requestCount)
        assertEquals("balance", channels.channelFleet("update_balance").text("task_id"))
        assertEquals("/tenant/api/channel/update_balance", mock.takeRequest().path)
        mock.enqueue(ok()); channels.changeKey(row, null, "enable_all_keys")
        val keys = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals("enable_all_keys", keys.text("action")); assertFalse(keys.has("key_index"))
    }

    @Test fun keyDisclosureRequiresItsOwnProofBoundToTheChannel() = runAs { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        val key = ChannelKeyRead(19)
        mock.enqueue(ok("""{"scope":"channel.key.read","methods":[{"method":"session","available":true},{"method":"2fa","available":true}]}"""))
        val methods = channels.verification(key)
        assertEquals(listOf("2fa"), methods.methods)
        assertEquals("channel.key.read", mock.takeRequest().requestUrl!!.queryParameter("scope"))
        assertTrue(runCatching { channels.verifyAndExecute(key, methods, "session", "") }.isFailure)
        assertTrue(runCatching { channels.verification(UserOperation(9, "disable")) }.isFailure)
        val future = System.currentTimeMillis() / 1000 + 60
        mock.enqueue(ok("""{"method":"2fa","scope":"admin.user.manage","expires_at":$future,"proof_token":"wrong"}"""))
        assertTrue(runCatching { channels.verifyAndExecute(key, methods, "2fa", "000000") }.isFailure)
        assertEquals(3, mock.requestCount); mock.takeRequest()
        mock.enqueue(ok("""{"method":"2fa","scope":"channel.key.read","expires_at":$future,"proof_token":"once"}"""))
        mock.enqueue(ok("""{"key":"temporary-display"}"""))
        val result = channels.verifyAndExecute(key, methods, "2fa", "000000")
        val verify = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals(19, verify.getJSONObject("context").getInt("channel_id"))
        assertEquals("temporary-display", result.getJSONObject("data").text("key"))
        val request = mock.takeRequest()
        assertEquals("POST", request.method); assertEquals("/tenant/api/channel/19/key", request.path)
        assertEquals("once", request.getHeader("X-Security-Proof"))
    }

    @Test fun upstreamPreviewNeverAppliesUnselectedModelsOrCrossesChannels() = runAs { api, mock ->
        val manager = Management(api, site(), Area.CHANNELS)
        val row = JSONObject().put("id", 5)
        mock.enqueue(ok("""{"channel_id":5,"add_models":["a","b"],"remove_models":["old"]}"""))
        val preview = manager.detectModels(row); mock.takeRequest()
        assertTrue(runCatching { manager.applyModels(row, preview, setOf("missing"), emptySet(), false) }.isFailure)
        assertTrue(runCatching { manager.applyModels(JSONObject().put("id", 6), preview, setOf("a"), emptySet(), false) }.isFailure)
        mock.enqueue(ok()); manager.applyModels(row, preview, setOf("a"), emptySet(), true)
        val body = JSONObject(mock.takeRequest().body.readUtf8())
        assertEquals(listOf("a"), body.getJSONArray("ignore_models").strings())
        assertEquals(0, body.getJSONArray("remove_models").length()); assertEquals(0, body.getJSONArray("add_models").length())
        assertEquals(3, mock.requestCount)
    }

    @Test fun credentialsAreWriteOnlyAndProtectedOptionsNeverLeakInErrors() = runAs { api, mock ->
        val settings = Management(api, site(), Area.OPTIONS)
        mock.enqueue(ok("""[{"key":"SMTPToken","value":"do-not-display"}]"""))
        assertFalse(settings.page(1, "SMTPToken", "credentials").items.single().has("value")); mock.takeRequest()
        assertTrue(runCatching { settings.replaceSecret("SMTPToken", " ") }.isFailure)
        assertTrue(runCatching { settings.updateOption("SMTPToken", "test") }.isFailure)
        assertTrue(runCatching { settings.updateOption("passkey.rp_id", "example.test") }.isFailure)
        assertFalse(editableOption("payment_setting.compliance_confirmed"))
        mock.enqueue(MockResponse().setBody("""{"success":false,"message":"bad do-not-display"}"""))
        val error = runCatching { settings.replaceSecret("SMTPToken", "do-not-display") }.exceptionOrNull() as ApiError
        assertEquals("", error.detail); assertEquals("/tenant/api/option/", mock.takeRequest().path)
        val oauth = Management(api, site(), Area.OAUTH)
        mock.enqueue(ok("""[{"id":17,"name":"Example","client_secret":"do-not-display"}]"""))
        val row = oauth.page(1, "").items.single(); mock.takeRequest(); assertFalse(row.has("client_secret"))
        val body = JSONObject().put("slug", "test").put("client_secret", "")
        oauthEndpoints.forEach { body.put(it, "https://example.test/$it") }
        assertTrue(runCatching { oauth.save(null, body) }.isFailure)
        mock.enqueue(ok()); oauth.save(row, body)
        val write = mock.takeRequest(); assertEquals("/tenant/api/custom-oauth-provider/17", write.path)
        assertFalse(JSONObject(write.body.readUtf8()).has("client_secret"))
        assertFalse(validHttpsEndpoint("https://foo:bar@example.test")); assertFalse(validHttpsEndpoint("http://example.test"))
    }

    @Test fun passkeyDomainSaveCarriesServerImpactReviewAndRejectsBlankProof() = runAs { api, mock ->
        val settings = Management(api, site(), Area.OPTIONS)
        val values = mapOf("rp_id" to "example.test", "legacy_rp_ids" to "", "origins" to "https://example.test")
        mock.enqueue(ok("""{"affected_credentials":1,"removal_confirmation":"intent"}"""))
        val preview = settings.passkeyDomains(values)
        val request = mock.takeRequest(); assertEquals("/tenant/api/option/passkey/domains", request.path)
        assertTrue(JSONObject(request.body.readUtf8()).getBoolean("preview"))
        assertTrue(runCatching { settings.passkeyDomains(values, "") }.isFailure)
        mock.enqueue(ok("{}")); settings.passkeyDomains(values, preview.text("removal_confirmation"))
        val save = JSONObject(mock.takeRequest().body.readUtf8()); assertFalse(save.getBoolean("preview"))
        assertEquals("intent", save.text("removal_confirmation"))
    }

    @Test fun metadataAndFiltersRespectNullCollectionsAndEncodedSearchPaths() = runAs { api, mock ->
        val models = Management(api, site(), Area.MODELS)
        mock.enqueue(ok()); assertTrue(models.missingModels().isEmpty()); mock.takeRequest()
        mock.enqueue(ok("""{"items":[],"total":0}"""))
        models.page(1, "", filters = mapOf("vendor" to "A&B", "status" to "0", "include_channel_models" to "true"))
        val url = mock.takeRequest().requestUrl!!
        assertEquals("/tenant/api/models/search", url.encodedPath)
        assertEquals("A&B", url.queryParameter("vendor")); assertEquals("0", url.queryParameter("status"))
        assertTrue(runCatching { models.page(1, "", filters = mapOf("p" to "99")) }.isFailure)
        assertFalse(Area.MODELS.allowed(site(sidebar = """{"admin":{"models":"0"}}"""), Account(JSONObject(root))))
        val group = Management(api, site(), Area.PREFILLS)
        mock.enqueue(ok()); group.save(null, JSONObject().put("type", "model").put("name", "group").put("items", "one\ntwo\none"))
        assertEquals(listOf("one", "two"), JSONObject(mock.takeRequest().body.readUtf8()).prefillItems())
    }

    @Test fun syncUsesPreFetchVersionAndPreservesZeroAndLocalPluginOverrides() = runAs { api, mock ->
        val prices = Management(api, site(), Area.PRICES)
        val source = JSONObject("""{"id":7,"name":"Test","base_url":"https://example.test","type":1}""")
        mock.enqueue(ok("""{"entries":[{"model_name":"a","version":"v1","configured":{"billing_setting.plugin_billing_expr":{"plugin":"fixed(1)"}}}],"empty_version":"new"}"""))
        mock.enqueue(ok("""{"test_results":[{"name":"Test(7)","status":"success"}],"prices":{
            "a":{"upstreams":{"Test(7)":{"model_ratio":1,"cache_ratio":0}}},
            "b":{"upstreams":{"Test(7)":{"model_price":0}}}}}"""))
        val candidates = prices.comparePrices(source)
        assertEquals("/tenant/api/option/model_pricing", mock.takeRequest().path)
        val fetch = mock.takeRequest(); assertEquals("/tenant/api/ratio_sync/fetch", fetch.path)
        assertEquals(7, JSONObject(fetch.body.readUtf8()).getJSONArray("upstreams").getJSONObject(0).getInt("id"))
        assertEquals("new", candidates.last().change.text("expected_version"))
        mock.enqueue(ok("""{"updated_models":["a"]}""")); prices.applyPrices(candidates.take(1))
        val save = mock.takeRequest(); assertEquals("PATCH", save.method)
        val item = JSONObject(save.body.readUtf8()).getJSONArray("changes").objects().single()
        assertEquals("v1", item.text("expected_version")); assertEquals("a", item.text("model_name"))
        assertEquals(0, item.getJSONObject("pricing").getInt("CacheRatio"))
        assertEquals("fixed(1)", item.getJSONObject("pricing").getJSONObject("billing_setting.plugin_billing_expr").text("plugin"))
    }

    @Test fun pricingRemovalIsRootOnlyEvenWhenStaffCanEditModelMetadata() = runAs(staff) { api, mock ->
        val models = Management(api, site(), Area.MODELS)
        assertTrue(runCatching { models.batch(setOf(1), "delete", removePricing = true) }.isFailure)
        assertEquals(1, mock.requestCount)
        mock.enqueue(ok("{}")); models.batch(setOf(1), "delete")
        val request = JSONObject(mock.takeRequest().body.readUtf8())
        assertFalse(request.getBoolean("remove_pricing")); assertFalse(request.getBoolean("remove_from_channels"))
    }

    @Test fun adminLogExportUsesScopedFiltersAndChecksLastReceipt() = runAs { api, mock ->
        val log = """{"created_at":1,"type":2,"username":"staff","channel":4,"model_name":"=1+1","other":{"cache_creation_tokens_5m":12,"cache_creation_tokens_1h":9,"admin_info":{"key":"never"}}}"""
        val done = """{"success":true,"data":{"count":1}}"""
        mock.enqueue(MockResponse().setBody("$log\n$done"))
        val lines = mutableListOf<String>()
        val count = api.exportLogs(site(), true, mapOf("model_name" to "a+b")) {
            val admin = with(it) { exportCells(site(), true, "Usage") }
            val self = with(it) { exportCells(site(), false, "Usage") }
            assertEquals(17, admin.size); assertEquals(15, self.size)
            assertEquals("21", admin[11]); assertFalse(self.contains("staff"))
            lines.add(csvLine(admin))
        }
        assertEquals(1, count)
        assertTrue(lines.single().contains("\"'=1+1\"")); assertFalse(lines.single().contains("never"))
        val request = mock.takeRequest()
        assertEquals("/tenant/api/log/export?model_name=a%2Bb", request.path)
        assertEquals("Bearer fixture", request.getHeader("Authorization"))
        for (short in listOf("$log\n", "$log\n$log\n$done", "$log\n$done\n$log", "$log\n{\"success\":false}", "")) {
            mock.enqueue(MockResponse().setBody(short))
            assertTrue(runCatching { api.exportLogs(site(), true, emptyMap()) {} }.isFailure)
            mock.takeRequest()
        }
    }

    @Test fun selfExportHonorsServerAndRoleAndEscapesSpreadsheetInput() = runAs(user) { api, mock ->
        val allow = Site.read(JSONObject().put("system_name", "test").put("version", "1").put("log_export_enabled", true))
        assertTrue(runCatching { api.exportLogs(site(), false, emptyMap()) {} }.isFailure)
        assertTrue(runCatching { api.exportLogs(allow, true, emptyMap()) {} }.isFailure)
        mock.enqueue(ok("""{"count":0}"""))
        assertEquals(0, api.exportLogs(allow, false, emptyMap()) {})
        assertEquals("/tenant/api/log/self/export", mock.takeRequest().path)
        assertEquals("\"'\t @test\",\"-42\",\"a\"\"b\",\"'＋abc\"\r\n", csvLine(listOf("\t @test", "-42", "a\"b", "＋abc")))
    }

    @Test fun providerSelectionPreservesCustomChannelSettingsAndRequestOrder() {
        val draft = mutableMapOf("type" to "61", "setting" to """{"task_plugin_key":"first","request_plugins":["b","a"],"custom":true}""",
            "settings" to """{"plugin_config":{"x":9},"plugin_routes":{},"custom":0}""", "models" to "personal")
        val old = JSONObject(draft)
        draft.changeProvider("61", JSONObject("""{"name":"Video","key":"second","models":["clip"]}"""))
        val changed = JSONObject(draft)
        assertTrue(changed.changesBindings(old))
        assertFalse(changed.changesBindings(changed))
        assertEquals("personal", draft["models"])
        assertTrue(draft.channelJson("setting")!!.getBoolean("custom"))
        assertEquals(listOf("b", "a"), draft.channelJson("setting")!!.getJSONArray("request_plugins").strings())
        assertEquals(0, draft.channelJson("settings")!!.getInt("custom"))
        assertFalse(draft.channelJson("settings")!!.has("plugin_config"))
        draft.changeProvider("1")
        assertFalse(draft.channelJson("setting")!!.has("task_plugin_key"))
    }

    @Test fun pluginBindingRequiresAnIndependentGrant() = runAs(staff.replace("\"write\":false", "\"write\":true,\"sensitive_write\":true")) { api, mock ->
        val channels = Management(api, site(), Area.CHANNELS)
        val item = JSONObject("""{"id":1,"type":1,"name":"channel"}""")
        val edit = JSONObject().put("setting", """{"request_plugins":["a"]}""")
        mock.enqueue(ok())
        for (result in listOf(runCatching { channels.save(item, edit) }, runCatching { channels.pluginOptions() },
            runCatching { channels.channelInstances() }, runCatching { channels.save(null, JSONObject().put("type", 61)) })) {
            assertEquals(Problem.PERMISSION, (result.exceptionOrNull() as? ApiError)?.problem)
        }
        assertEquals(1, mock.requestCount)
    }

    @Test fun pluginSourcesUseArrayContractAndRejectStaleSnapshot() = runAs { api, mock ->
        val plugins = Management(api, site(), Area.PLUGINS)
        val next = PluginSource("Direct", "https://example.test/source.json")
        mock.enqueue(ok("[]")); mock.enqueue(ok())
        plugins.updateSources(emptyList(), listOf(next))
        assertEquals("/tenant/api/plugin/task/marketplace/sources", mock.takeRequest().path)
        val update = mock.takeRequest()
        assertEquals("PUT", update.method)
        assertEquals(next.index, org.json.JSONArray(update.body.readUtf8()).getJSONObject(0).getString("index_url"))
        mock.enqueue(ok("""[{"name":"Other","index_url":"https://example.test/other"}]"""))
        val error = runCatching { plugins.updateSources(emptyList(), listOf(next)) }.exceptionOrNull()
        assertEquals(Problem.CONFLICT, (error as? ApiError)?.problem)
        assertEquals(4, mock.requestCount)
    }

    @Test fun dryRunIsNeverSentToUpstreamAndEmptyInstanceListCanBeInitialized() = runAs { api, mock ->
        val proc = Management(api, site(), Area.PROCESSING)
        mock.enqueue(ok("""{"instances":null}"""));mock.enqueue(ok())
        proc.changeInstance(null, JSONObject().put("plugin", "fixture").put("enabled", false))
        mock.takeRequest()
        val saved = JSONObject(mock.takeRequest().body.readUtf8()).getJSONArray("instances")
        assertEquals(1, saved.length()); assertFalse(saved.getJSONObject(0).getBoolean("enabled"))
        mock.enqueue(ok("""{"steps":[]}"""))
        proc.tryProcessing("claude", "local", "default", 3, JSONObject(), "local sample")
        val request = mock.takeRequest()
        assertEquals("/tenant/api/request_plugin/dry_run", request.path)
        val draft = JSONObject(request.body.readUtf8())
        assertEquals("/v1/messages", draft.getString("path")); assertEquals(3, draft.getInt("channel_id"))
        assertEquals("local sample", draft.getString("reply"))
    }

    @Test fun planUpdatesRetainProviderIdsAndExplicitZeroOrFalse() = runAs { api, mock ->
        val old = JSONObject("""{"id":5,"stripe_price_id":"existing","enabled":false,"sort_order":9,"allow_wallet_overflow":true}""")
        mock.enqueue(ok())
        Management(api, site(), Area.PLANS).save(old, JSONObject().put("sort_order", 0).put("allow_wallet_overflow", false))
        val request = mock.takeRequest()
        assertEquals("/tenant/api/subscription/admin/plans/5", request.path)
        val updated = JSONObject(request.body.readUtf8()).getJSONObject("plan")
        assertFalse(updated.getBoolean("enabled")); assertFalse(updated.getBoolean("allow_wallet_overflow"))
        assertEquals("existing", updated.getString("stripe_price_id")); assertEquals(0, updated.getInt("sort_order"))
    }
}
