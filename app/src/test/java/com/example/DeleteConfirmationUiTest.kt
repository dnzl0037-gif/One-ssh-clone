package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.cloud.CloudServerProfile
import com.example.model.AppSettings
import com.example.model.ConnectionState
import com.example.model.ProfileType
import com.example.model.TrafficSnapshot
import com.example.model.TunnelProfile
import com.example.ui.screens.CloudServicesScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.theme.MyTunnelTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeleteConfirmationUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `home screen requires confirmation before deleting config`() {
        val profile = TunnelProfile(id = "cfg-1", type = ProfileType.SSH, name = "Work VPN")
        var deletedId: String? = null

        composeRule.setContent {
            MyTunnelTheme {
                HomeScreen(
                    selectedTab = ProfileType.SSH,
                    profiles = listOf(profile),
                    activeProfile = profile,
                    settings = AppSettings(),
                    connectionState = ConnectionState.DISCONNECTED,
                    statusDetail = "",
                    traffic = TrafficSnapshot(),
                    totalRxBytes = 0L,
                    totalTxBytes = 0L,
                    bannerMessage = "",
                    errorBanner = null,
                    hotspotAddress = null,
                    hostKeyWarning = null,
                    onTabSelected = {},
                    onConnectToggle = {},
                    onSelectProfile = {},
                    onNewProfile = {},
                    onEditProfile = {},
                    onDeleteProfile = { deletedId = it },
                    onOpenImport = {},
                    onOpenLogs = {},
                    onResetTraffic = {},
                    onDismissError = {},
                    onDismissBanner = {},
                    onAcceptHostKey = {},
                    onDismissHostKey = {}
                )
            }
        }

        // Scroll to the profile item inside LazyColumn before tapping delete
        composeRule.onNodeWithTag("home_lazy_column")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("profile_item_cfg-1"))
        composeRule.waitForIdle()

        // First tap only opens the confirmation dialog and does not delete yet
        composeRule.onNodeWithTag("delete_profile_cfg-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_profile_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Delete config?").assertIsDisplayed()
        assertEquals(null, deletedId)

        // Cancel dismisses without deleting
        composeRule.onNodeWithTag("cancel_delete_profile_button").performClick()
        composeRule.waitForIdle()
        assertEquals(null, deletedId)

        // Second attempt + Confirm performs the delete
        composeRule.onNodeWithTag("delete_profile_cfg-1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_profile_button").performClick()
        composeRule.waitForIdle()
        assertEquals("cfg-1", deletedId)
    }

    @Test
    fun `cloud services screen requires confirmation before deleting unlocked cloud server`() {
        val server = CloudServerProfile(
            id = "srv-1",
            name = "My Cloud",
            url = "https://cloud.example.com",
            isLocked = false,
            isActive = true
        )
        var removedId: String? = null

        composeRule.setContent {
            MyTunnelTheme {
                CloudServicesScreen(
                    servers = listOf(server),
                    deviceId = "mt-dev-123",
                    isBusy = false,
                    onSelectServer = {},
                    onSaveServer = {},
                    onRemoveServer = { removedId = it },
                    onTestConnection = {},
                    onRefreshServer = {},
                    onOpenDiagnostics = {},
                    onCopyDeviceId = {},
                    onBack = {}
                )
            }
        }

        // Tap delete -> must show confirmation dialog and NOT remove immediately
        composeRule.onNodeWithTag("delete_cloud_server_srv-1").performClick()
        composeRule.onNodeWithTag("delete_cloud_server_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Delete cloud server?").assertIsDisplayed()
        assertEquals(null, removedId)

        // Cancel keeps server
        composeRule.onNodeWithTag("cancel_delete_cloud_server_button").performClick()
        assertEquals(null, removedId)

        // Confirm removes server
        composeRule.onNodeWithTag("delete_cloud_server_srv-1").performClick()
        composeRule.onNodeWithTag("confirm_delete_cloud_server_button").performClick()
        assertEquals("srv-1", removedId)
    }
}
