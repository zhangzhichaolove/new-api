package peak.chao.newapi

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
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
    @get:Rule val compose = createComposeRule()
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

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
