package pl.jankonkol.animevault

import androidx.media3.datasource.*
import java.io.IOException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

@androidx.media3.common.util.UnstableApi
open class LabPlayerActivity : PlayerActivity() {
    val engine get() = player
    private val foreignOpens = AtomicInteger()
    private val totalOpens = AtomicInteger()
    private val failedOpens = AtomicInteger()
    val unexpected get() = foreignOpens.get()
    val opens get() = totalOpens.get()
    val offlineOpens get() = failedOpens.get()
    @Volatile var offline = false

    override fun upstream() = DataSource.Factory {
        val source = DefaultDataSource.Factory(this).createDataSource()
        object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long {
                if (dataSpec.uri.host != "storage.googleapis.com") {
                    foreignOpens.incrementAndGet()
                    throw IOException("Unexpected host")
                }
                totalOpens.incrementAndGet()
                if (offline) {
                    failedOpens.incrementAndGet()
                    throw UnknownHostException("Lab offline")
                }
                return source.open(dataSpec.withUri(android.net.Uri.parse("asset:///" + dataSpec.uri.lastPathSegment)))
            }
            override fun getUri() = source.uri?.let { android.net.Uri.parse("https://storage.googleapis.com/" + it.lastPathSegment) }
        }
    }
}

@androidx.media3.common.util.UnstableApi
class LargePlayerActivity : LabPlayerActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        val config = android.content.res.Configuration(newBase.resources.configuration)
        config.fontScale = 2f
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }
}
