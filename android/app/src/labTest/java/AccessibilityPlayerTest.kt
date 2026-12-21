package pl.jankonkol.animevault

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Rect
import android.os.Process
import android.os.SystemClock
import android.test.InstrumentationTestCase
import android.view.KeyEvent
import android.view.View
import androidx.media3.common.Player
import pl.jankonkol.animevault.sounds

@androidx.media3.common.util.UnstableApi
class AccessibilityPlayerTest : InstrumentationTestCase() {
    private val ctx by lazy { instrumentation.targetContext.also { check(it.packageName.endsWith(".lab")) } }
    private val marker by lazy { ctx.filesDir.resolve("large-player-pid") }
    private lateinit var activity: LargePlayerActivity
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun waitFor(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime()+8000
        while(SystemClock.elapsedRealtime()<deadline) {
            var ok=false
            main { ok=condition() }
            if(ok) return
            SystemClock.sleep(40)
        }
        fail(label)
    }
    private fun start(ext: String) {
        val root="https://storage.googleapis.com/roles"
        activity=instrumentation.startActivitySync(Intent(ctx,LargePlayerActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra("source","$root.$ext").putExtra("vtt-pl","$root.vtt")) as LargePlayerActivity
        ready()
    }
    private fun ready() {
        waitFor("ready") { activity.engine?.playbackState==Player.STATE_READY }
        main {
            check(activity.resources.configuration.fontScale==2f)
            val choices=activity.engine!!.currentTracks.sounds()
            check(choices.size==2 && choices.all { it.language=="pl" })
        }
    }
    private fun finishPlayer() {
        main { activity.finish() }
        instrumentation.waitForIdleSync()
        check(activity.unexpected==0)
    }
    private fun key(code: Int, modifiers: Int = 0) {
        main {
            for (event in listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP))
                activity.dispatchKeyEvent(KeyEvent(0,0,event,code,0,modifiers))
        }
    }
    private fun button(tag: String) = activity.window.decorView.findViewWithTag<View>(tag)
    private fun focus(tag: String) {
        main { check(button(tag).requestFocusFromTouch()) }
        waitFor("focus $tag") { button(tag).isFocused }
    }
    private fun enter() = key(KeyEvent.KEYCODE_ENTER)
    private fun traversal() {
        focus("back")
        for (tag in listOf("back","play","rewind","forward","sound","text","size","contrast")) {
            if(tag!="back") key(KeyEvent.KEYCODE_TAB)
            waitFor("tab $tag") {
                val b=button(tag)
                val rect=Rect()
                b.isFocused && b.getGlobalVisibleRect(rect) && rect.width()>=b.width-1 && rect.height()>=b.height-1
            }
        }
        for (tag in listOf("size","text","sound","forward","rewind","play","back")) {
            key(KeyEvent.KEYCODE_TAB,KeyEvent.META_SHIFT_ON)
            waitFor("shift-tab $tag") { button(tag).isFocused }
        }
    }
    private fun choose(index: Int) {
        focus("sound")
        enter()
        waitFor("audio $index") { activity.engine!!.currentTracks.sounds()[index].selected &&
            activity.engine!!.playbackState==Player.STATE_READY }
    }
    fun testControls() {
        check(ctx.getSharedPreferences("media-languages",0).edit().clear().commit())
        marker.writeText(Process.myPid().toString())
        for (ext in listOf("mp4","m3u8")) {
            start(ext)
            try {
                traversal()
                val monitor=instrumentation.addMonitor(LargePlayerActivity::class.java.name,null,false)
                val was=activity.resources.configuration.orientation
                main {
                    activity.requestedOrientation=if (was==1) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                val next=instrumentation.waitForMonitorWithTimeout(monitor,8000)
                instrumentation.removeMonitor(monitor)
                check(activity.unexpected==0)
                activity=next as LargePlayerActivity
                ready()
                check(activity.resources.configuration.orientation!=was)
                traversal()
                focus("play")
                enter()
                waitFor("pause") { !activity.engine!!.playWhenReady }
                focus("forward")
                enter()
                waitFor("seek") { activity.engine!!.currentPosition>=10000 }
                focus("rewind")
                enter()
                waitFor("rewind") { activity.engine!!.currentPosition<10000 }
                val choices=mutableListOf<Boolean>()
                main { choices.addAll(activity.engine!!.currentTracks.sounds().map { it.described }) }
                if (ext=="m3u8") check(!choices[0] && choices[1])
                repeat(10) { i -> choose(1-i%2) }
                if (ext=="m3u8") {
                    choose(1)
                    focus("size")
                    enter()
                    waitFor("size") { activity.captionSize==150 }
                    focus("contrast")
                    enter()
                    waitFor("contrast") { activity.highContrast }
                    focus("text")
                    enter()
                    enter()
                    focus("play")
                    enter()
                    waitFor("visible captions") { activity.engine!!.currentCues.cues.any { it.text.toString()=="PL" } }
                }
                instrumentation.sendStatus(2,android.os.Bundle().apply {
                    putString("stream","$ext switches=10 adFlags=$choices focus=8x2 fontScale=2\n")
                })
            } finally { finishPlayer() }
        }
    }
    fun testReopen() {
        check(marker.readText()!=Process.myPid().toString())
        start("m3u8")
        try {
            waitFor("persisted settings") {
                val p=activity.engine!!
                activity.highContrast && activity.captionSize==150 && p.currentTracks.sounds().any { it.selected && it.described } &&
                    p.currentCues.cues.any { it.text.toString()=="PL" }
            }
        } finally { finishPlayer() }
    }
}
