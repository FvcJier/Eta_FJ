package io.github.mangi.eta.ui.state

import android.app.Application
import android.content.ComponentName
import android.provider.Settings
import io.github.mangi.eta.R
import io.github.mangi.eta.agent.accessibility.AgentAccessibilityService
import io.github.mangi.eta.ui.model.PermissionStatusUi
import io.github.mangi.eta.ui.state.buildPermissionHealthState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PermissionHealthStoreTest {
    @Test
    fun enabledAccessibilityWithoutServiceConnectionShowsWarning() {
        val context = RuntimeEnvironment.getApplication()
        val service = ComponentName(context, AgentAccessibilityService::class.java)
        val setting = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val resolver = context.contentResolver

        Settings.Secure.putString(resolver, setting, service.flattenToShortString())
        val disconnected = buildPermissionHealthState(context).items.single { it.id == "accessibility" }

        assertEquals(PermissionStatusUi.Warning, disconnected.status)
        assertEquals(context.getString(R.string.accessibility_enabled_not_connected), disconnected.summary)
        assertEquals(context.getString(R.string.state_ui_go_to_settings_1f2998), disconnected.primaryActionLabel)

        Settings.Secure.putString(resolver, setting, null)
        val disabled = buildPermissionHealthState(context).items.single { it.id == "accessibility" }

        assertEquals(PermissionStatusUi.Missing, disabled.status)
        assertEquals(context.getString(R.string.permission_accessibility_summary), disabled.summary)
    }
}
