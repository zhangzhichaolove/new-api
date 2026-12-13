package peak.chao.newapi

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import peak.chao.newapi.data.Account
import peak.chao.newapi.data.Site
import peak.chao.newapi.ui.AdminCenter
import peak.chao.newapi.ui.AdminSections
import peak.chao.newapi.ui.ConsoleTabs
import peak.chao.newapi.ui.Screen
import peak.chao.newapi.ui.ScrollPage
import peak.chao.newapi.ui.SettingsFeatures
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import peak.chao.newapi.data.Gateway
import peak.chao.newapi.data.Renewal
import peak.chao.newapi.data.Server
import peak.chao.newapi.data.SessionStore
import peak.chao.newapi.ui.Fetch
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class ConsoleDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun logsAreInSettingsAndFeatureAccessChangesWithAccountAndSite() {
        val account = mutableStateOf(Account(JSONObject("""{"id":1,"username":"member","role":1}""")))
        val modules = JSONObject("""{"pricing":false,"modelMonitor":{"enabled":true,"adminOnly":true}}""")
        val site = mutableStateOf(Site.read(JSONObject().put("version", "1").put("system_name", "Local").put("HeaderNavModules", modules)))
        val destination = mutableStateOf(Screen.HOME)
        compose.setContent {
            Column {
                ConsoleTabs(destination.value) { destination.value = it }
                if (destination.value == Screen.SETTINGS) SettingsFeatures(site.value, account.value) { destination.value = it }
            }
        }
        compose.onNodeWithTag("LOGS").assertDoesNotExist()
        compose.onNodeWithTag("SETTINGS").performClick()
        compose.onNodeWithTag("LOGS").assertIsDisplayed()
        compose.onNodeWithTag("ADMIN").assertDoesNotExist()
        compose.onNodeWithTag("MONITOR").assertDoesNotExist()
        compose.onNodeWithTag("MARKET").assertDoesNotExist()
        compose.runOnIdle { account.value = Account(JSONObject("""{"id":2,"username":"owner","role":100}""")) }
        compose.onNodeWithTag("ADMIN").assertIsDisplayed()
        compose.onNodeWithTag("MONITOR").assertIsDisplayed()
        compose.onNodeWithTag("MARKET").assertDoesNotExist()
        compose.runOnIdle { site.value = Site.read(JSONObject("""{"system_name":"Local","version":"2","HeaderNavModules":{"modelMonitor":false}}""")) }
        compose.onNodeWithTag("MARKET").assertIsDisplayed()
        compose.onNodeWithTag("MONITOR").assertDoesNotExist()
        compose.onNodeWithText(target.getString(R.string.logs)).performClick()
        compose.runOnIdle { assertEquals(Screen.LOGS, destination.value) }
    }

    @Test fun administratorMenuAppliesServerSidebarAndFineGrainedGrants() {
        val site = Site.read(JSONObject("""{"system_name":"Test","version":"1","SidebarModulesAdmin":{"admin":{"models":false}}}"""))
        val user = mutableStateOf(Account(JSONObject("""{"id":9,"username":"operator","role":10,"permissions":{"admin_permissions":{"channel":{"read":true}}}}""")))
        compose.setContent { ScrollPage { AdminSections(site, user.value) {} } }
        compose.onNodeWithTag("ADMIN_CHANNELS").assertIsDisplayed()
        compose.onNodeWithTag("ADMIN_USERS").assertIsDisplayed()
        compose.onNodeWithTag("ADMIN_MODELS").assertDoesNotExist()
        compose.onNodeWithTag("ADMIN_AUDIT").assertDoesNotExist()
        compose.onNodeWithTag("ADMIN_OPTIONS").assertDoesNotExist()
        compose.runOnIdle { user.value = Account(JSONObject("""{"id":1,"username":"owner","role":100}""")) }
        compose.onNodeWithTag("ADMIN_PRICES").assertIsDisplayed()
        compose.onNodeWithTag("ADMIN_OPTIONS").assertIsDisplayed()
        compose.onNodeWithTag("ADMIN_MODELS").assertDoesNotExist()
        compose.onNodeWithTag("ADMIN_AUDIT").performScrollTo().assertIsDisplayed()
    }

    private fun withAdminConsole(test: (MockWebServer) -> Unit) {
        MockWebServer().use { server ->
            val address = requireNotNull(Server.parse(server.url("/").toString(), debug = true))
            Gateway(address).use { api ->
                server.enqueue(MockResponse().setBody("""{"success":true,"data":{"id":1,"username":"owner","role":100}}"""))
                val user = runBlocking { api.personalLogin("fixture") }
                val metadata = JSONObject("""{"system_name":"Fixture","version":"1"}""")
                val site = mutableStateOf(Site.read(metadata))
                compose.setContent {
                    Column(Modifier.height(480.dp)) {
                        AdminCenter(api, site.value, user, { site.value = Site.read(metadata) }) {}
                    }
                }
                test(server)
            }
        }
    }

    private fun awaitText(text: String) {
        compose.waitUntil(60_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun adminBackRestoresBothListAndMenuPositions() = withAdminConsole { server ->
        val jobs = (1..20).joinToString { """{"id":$it,"type":"Task $it","result":"Result $it"}""" }
        val response = """{"success":true,"data":[$jobs],"total":20}"""
        server.enqueue(MockResponse().setBody(response))
        val menu = compose.onNodeWithTag("ADMIN_JOBS").performScrollTo()
        val menuTop = menu.fetchSemanticsNode().boundsInRoot.top
        compose.onNodeWithText(target.getString(R.string.jobs)).performClick()
        awaitText("Task 16")
        compose.onNodeWithText(target.getString(R.string.admin_actions)).performClick()
        val row = compose.onNodeWithText("Task 16").performScrollTo()
        val rowTop = row.fetchSemanticsNode().boundsInRoot.top
        row.performClick()
        awaitText("Result 16")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        awaitText("Task 15")
        assertEquals(rowTop, row.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription(target.getString(R.string.back)).performClick()
        assertEquals(menuTop, menu.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun savingAnOptionRestoresPositionAfterReloadAndClampsToShorterLists() = withAdminConsole { server ->
        fun options(updated: Boolean): MockResponse {
            val rows = (10..26).joinToString { """{"key":"Switch$it","value":"${updated && it == 24}"}""" }
            return MockResponse().setBody("""{"success":true,"data":[$rows]}""")
        }
        server.enqueue(options(false))
        compose.onNodeWithText(target.getString(R.string.system_options)).performScrollTo().performClick()
        awaitText("Switch24")
        val row = compose.onNodeWithText("Switch24").performScrollTo()
        val top = row.fetchSemanticsNode().boundsInRoot.top
        row.performClick()
        val enabled = target.getString(R.string.enabled)
        awaitText(enabled)
        compose.onNodeWithText(enabled).performClick()
        val save = target.getString(R.string.save)
        compose.onNodeWithText(save).performClick()
        server.enqueue(options(false)) // Check for concurrent edits.
        server.enqueue(MockResponse().setBody("""{"success":true}"""))
        server.enqueue(options(true))
        compose.onNode(hasText(save) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        awaitText("Switch23")
        assertEquals(top, row.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithText(enabled).assertIsDisplayed()
        server.enqueue(MockResponse().setBody("""{"success":true,"data":[{"key":"OnlyOption","value":"false"}]}"""))
        compose.onNodeWithContentDescription(target.getString(R.string.refresh)).performClick()
        awaitText("OnlyOption")
        compose.onNodeWithText("OnlyOption").assertIsDisplayed()
    }

    @Test fun accessibleToggleAcceptsTapsOnItsLabelAndExposesState() {
        val enabled = mutableStateOf(false)
        compose.setContent { peak.chao.newapi.ui.ToggleLine("Feature", enabled.value) { enabled.value = it } }
        compose.onNodeWithText("Feature").assertIsOff().performClick().assertIsOn()
        compose.runOnIdle { assertTrue(enabled.value) }
    }

    @Test fun credentialsAndAdminToolsAreNotListedForOrdinaryAccounts() {
        val ordinary = Account(JSONObject("""{"id":12,"username":"reader","role":1}"""))
        val site = Site.read(JSONObject("""{"system_name":"Fixture","version":"1"}"""))
        compose.setContent { ScrollPage { AdminSections(site, ordinary) {} } }
        for (area in peak.chao.newapi.data.Area.entries) compose.onNodeWithTag("ADMIN_${area.name}").assertDoesNotExist()
    }

    // Opt in with -e targetSite <https deployment>. No external requests by default.
    @Test fun httpsProbeCanCloseFromTheUiThread() {
        val targetSite = InstrumentationRegistry.getArguments().getString("targetSite")
        assumeNotNull(targetSite)
        val server = requireNotNull(Server.parse(requireNotNull(targetSite), debug = false))
        val site = runBlocking {
            withContext(Dispatchers.Main) { Gateway(server).use { it.status() } }
        }
        assertTrue(site.name.isNotBlank())
    }

    @Test fun filterPageRefreshAndRetryReplaceThePreviousResult() {
        val filter = mutableIntStateOf(0)
        val page = mutableIntStateOf(1)
        val refresh = mutableIntStateOf(0)
        var failNext = false
        compose.setContent {
            val key = "${filter.intValue}:${page.intValue}:${refresh.intValue}"
            Fetch(filter.intValue, page.intValue, refresh.intValue, fetch = {
                if (failNext) {
                    failNext = false
                    throw IOException()
                }
                key
            }) { Text(it) }
        }
        compose.onNodeWithText("0:1:0").assertIsDisplayed()
        compose.runOnIdle { filter.intValue = 2 }
        compose.onNodeWithText("2:1:0").assertIsDisplayed()
        compose.runOnIdle { page.intValue++ }
        compose.onNodeWithText("2:2:0").assertIsDisplayed()
        compose.runOnIdle { failNext = true; refresh.intValue++ }
        compose.onNodeWithText("2:2:0").assertDoesNotExist()
        compose.onNodeWithText(target.getString(R.string.retry)).performClick()
        compose.onNodeWithText("2:2:1").assertIsDisplayed()
    }

    @Test fun encryptedSessionStaysBoundToTheSelectedDeployment() {
        val testPrefs = "gateway-device-test"
        val isolated = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(testPrefs, mode)
        }
        val prefs = target.getSharedPreferences(testPrefs, Context.MODE_PRIVATE)
        val a = requireNotNull(Server.parse("https://example.test/first/api", false))
        val b = requireNotNull(Server.parse("https://example.test/second", false))
        val renewal = Renewal("test-session", "test-refresh-credential")
        try {
            val store = SessionStore(isolated)
            store.select(a)
            store.save(a, renewal)
            val encrypted = requireNotNull(prefs.getString("session", null))
            assertFalse(encrypted.contains(renewal.cookie))
            val restarted = SessionStore(isolated)
            assertEquals(a.address, restarted.address)
            assertEquals(renewal.cookie, restarted.load(a)?.cookie)
            assertNull(restarted.load(b))
            restarted.select(b)
            store.save(a, renewal)
            assertNull(restarted.load(b))
            assertFalse(prefs.contains("session"))
            // Copying the ciphertext across deployment prefixes must not restore a session.
            assertTrue(prefs.edit().putString("session", encrypted).commit())
            assertNull(restarted.load(b))
            assertFalse(prefs.contains("session"))
            assertEquals(b.address, SessionStore(isolated).address)
        } finally {
            target.deleteSharedPreferences(testPrefs)
        }
    }
}
