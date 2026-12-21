package com.borodutch.absplus

import android.content.ClipboardManager
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/** *Send feedback*: the same email as on iOS, and the clipboard when no mail app takes it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedbackTest {
    @Test fun theEmail() {
        val f = feedback("Android", "1.4.0", "12", "Android 15", "Google Pixel 8a", "en-US")
        assertEquals("ABS+ feedback (Android 1.4.0)", f.subject)
        assertEquals("\n\n--\nApp: ABS+ Android 1.4.0 (12)\nSystem: Android 15\nDevice: Google Pixel 8a\nLanguage: en-US\n", f.body)
        assertEquals("mailto:absplus@borodutch.com?subject=ABS%2B%20feedback%20(Android%201.4.0)" +
            "&body=%0D%0A%0D%0A--%0D%0AApp%3A%20ABS%2B%20Android%201.4.0%20(12)%0D%0ASystem%3A%20Android%2015%0D%0A" +
            "Device%3A%20Google%20Pixel%208a%0D%0ALanguage%3A%20en-US%0D%0A", f.url)
        assertEquals("To: absplus@borodutch.com\nSubject: ABS+ feedback (Android 1.4.0)\n\nApp: ABS+ Android 1.4.0 (12)\n" +
            "System: Android 15\nDevice: Google Pixel 8a\nLanguage: en-US\n", f.text)
    }

    @Test fun opensTheMailAppElseCopies() {
        val a = Robolectric.buildActivity(Main::class.java).create().get()
        a.sendFeedback()
        val sent = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, sent.action)
        assertTrue(sent.dataString!!.startsWith("mailto:absplus@borodutch.com?subject=ABS%2B%20feedback%20(Android%20"))
        assertTrue(sent.getStringExtra(Intent.EXTRA_TEXT)!!.startsWith("\n\n--\nApp: ABS+ Android "))

        shadowOf(a.application).checkActivities(true) // no app handles mailto:
        a.sendFeedback()
        val clip = a.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertTrue(clip, clip.startsWith("To: absplus@borodutch.com\nSubject: ABS+ feedback (Android "))
        assertEquals(a.getString(R.string.feedback_copied), ShadowToast.getTextOfLatestToast())
    }
}
