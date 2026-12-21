package pl.jankonkol.animevault

import android.test.InstrumentationTestCase
import android.Manifest
import android.content.pm.PackageManager
import pl.jankonkol.animevault.data.*

class NotificationJourneyTest : InstrumentationTestCase() {
    fun testGranted() {
        val ctx = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val prefs = ctx.getSharedPreferences("alerts",0)
        val manager = ctx.alertChannels()
        fun rows() = manager.activeNotifications.filter {
            it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0
        }
        val updated = HubBundlePayload(libraryEntries=listOf(
            LibraryEntry("a","A",relatedSeasons=listOf(RelatedSeason("B")))),
            airingSchedule=listOf(AiringEntry("a","A",2,1234)))
        check(prefs.edit().putBoolean("enabled",true).commit())
        manager.cancelAll()
        if (ctx.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
            automation.grantRuntimePermission(ctx.packageName,permission)
        assertTrue("OS enabled",manager.areNotificationsEnabled())
        assertEquals(PackageManager.PERMISSION_GRANTED,ctx.checkSelfPermission(permission))
        val fixture = VaultJourneyTest()
        val hub = fixture.Transport()
        val repo = LocalVaultRepository(ctx.cacheDir.resolve("alerts-" + java.util.UUID.randomUUID()))
        val client = hub.client(repo)
        fun pull() = syncAndNotify(ctx,repo,client,fixture.credentials,true)
        pull()
        assertTrue(rows().isEmpty())
        assertNotNull(repo.views.value.lastHubSequence)
        hub.snapshot = updated
        hub.revision++
        pull()
        assertEquals(1,repo.views.value.bundle.libraryEntries.size)
        assertEquals(1,Alert.LIBRARY.count(HubBundlePayload(),repo.views.value.bundle))
        for (i in 1..30) {
            if (rows().size == 3) break
            Thread.sleep(100)
        }
         assertEquals(3, rows().size)
        assertEquals(Alert.entries.map { it.channel }.toSet(), rows().map { it.notification.channelId }.toSet())
        fun times() = rows().associate { it.tag to it.postTime }
        val original = times()
        repeat(2) {
            hub.revision++
            pull()
        }
        Thread.sleep(250)
        assertEquals(original,times())
        manager.cancelAll()
    }

    fun testRevoked() {
        val ctx = instrumentation.targetContext
        assertEquals(PackageManager.PERMISSION_DENIED,ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(ctx.getSharedPreferences("alerts",0).getBoolean("enabled",false))
        assertEquals(0,syncAlerts(ctx, HubBundlePayload(), HubBundlePayload(libraryEntries=listOf(LibraryEntry("a","A")))))
        assertEquals(0,ctx.alertChannels().activeNotifications.size)
        ctx.getSharedPreferences("alerts",0).edit().remove("enabled").commit()
    }
}
