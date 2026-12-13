package com.borodutch.absplus

import android.content.Intent
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.TimeUnit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.robolectric.RuntimeEnvironment

/** Real service ExoPlayer + MediaSession + MediaController, including the actual full-player buttons.
 * Synthetic local PCM files supply real seekable timelines. Disposable loopback login, no real account or fake Player.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookSkipTest {
    private lateinit var controller: MediaController
    private lateinit var items: List<MediaItem>
    private lateinit var session: MediaSession
    private lateinit var service: PlayerService
    private val twoFiles = Now("skip-fixture", null, "Two files", "Fixture", listOf(
        Track("one", ".wav", 0, 100.0, 0.0), Track("two", ".wav", 0, 50.0, 100.0)))
    private var book = twoFiles

    private fun drainUntil(message: () -> String = { "Media3 command did not settle" }, check: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!check() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(message(), check())
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun withSession(fixture: Now = twoFiles, test: (Main, Player, MediaController) -> Unit) {
        book = fixture
        Abs.init(RuntimeEnvironment.getApplication())
        Abs.logout()
        login()
        Abs.offline = true
        val activity = Robolectric.buildActivity(Main::class.java).create()
        val serviceController = Robolectric.buildService(PlayerService::class.java).create()
        service = serviceController.get()
        val field = PlayerService::class.java.getDeclaredField("session").apply { isAccessible = true }
        session = field.get(service) as MediaSession
        val future = MediaController.Builder(activity.get(), session.token).buildAsync()
        try {
            drainUntil { future.isDone }
            controller = future.get()
            Main::class.java.getDeclaredField("ctl").apply { isAccessible = true }.set(activity.get(), controller)
            val captured = Abs.scope(playback = true)
            Abs.bindPlayback(book, captured)
            items = book.tracks.mapIndexed { i, track ->
                val size = (track.duration * 8000 * 2).toInt()
                val wav = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
                wav.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
                    .putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
                val file = java.io.File(activity.get().cacheDir, "skip-fixture-$i.wav")
                file.writeBytes(wav.array())
                val id = Abs.mediaId(book, captured, i)
                MediaItem.Builder().setMediaId(id).setCustomCacheKey(captured.generation.toString()).setUri(file.toURI().toString()).build()
            }
            session.player.setMediaItems(items, 0, 0)
            session.player.setPlaybackSpeed(1.5f)
            session.player.prepare()
            drainUntil { controller.mediaItemCount == book.tracks.size && controller.isCommandAvailable(Player.COMMAND_SEEK_BACK) }
            test(activity.get(), session.player, controller)
        } finally {
            Abs.clearPlayback() // no progress push during fixture teardown
            MediaController.releaseFuture(future)
            shadowOf(Looper.getMainLooper()).idle()
            serviceController.destroy()
            activity.destroy()
        }
    }

    private fun login() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/login") { x ->
            x.requestBody.close()
            val body = """{"user":{"id":"skip-fixture-user","username":"fixture","accessToken":"fixture"}}""".toByteArray()
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }
        server.start()
        try { Abs.login("http://127.0.0.1:${server.address.port}", "fixture", "fixture", true) }
        finally { server.stop(0) }
    }

    private fun raw(p: Player) = (p as BookPlayer).wrappedPlayer

    private fun position(p: Player, t: Double) {
        val (i, ms) = book.at(t)
        raw(p).seekTo(i, ms)
        drainUntil({ "Position $t: controller ${controller.currentMediaItemIndex}/${controller.currentPosition}, back ${controller.isCommandAvailable(Player.COMMAND_SEEK_BACK)}, forward ${controller.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)}, player ${raw(p).currentMediaItemIndex}/${raw(p).currentPosition} ${p.currentPosition}" }) {
            controller.currentMediaItemIndex == i && controller.currentPosition == (t * 1000).toLong() &&
            controller.isCommandAvailable(Player.COMMAND_SEEK_BACK) && controller.isCommandAvailable(Player.COMMAND_SEEK_FORWARD) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun expect(p: Player, time: Double, play: Boolean = false) {
        // Even a clamped/no-op command must leave the session queue before the next seed seek.
        shadowOf(Looper.getMainLooper()).idle()
        // ExoPlayer resolves a seek to the exact duration to the final millisecond.
        val tolerance = if (time == book.duration) 0.0011 else 0.0
        drainUntil({ "Expected $time, actual ${Abs.pos(p, book)}, state ${p.playbackState}, error ${p.playerError}, play ${p.playWhenReady}" }) { kotlin.math.abs(Abs.pos(p, book) - time) <= tolerance }
        val (i, ms) = book.at(time)
        assertEquals(i, raw(p).currentMediaItemIndex)
        assertEquals(ms.toDouble(), raw(p).currentPosition.toDouble(), tolerance * 1000)
        assertEquals(play, p.playWhenReady)
        assertEquals(1.5f, p.playbackParameters.speed, 0f)
    }

    @Test fun fullPlayerButtonsCrossFilesAndClampTheWholeBook() = withSession { a, p, _ ->
        Main::class.java.getDeclaredMethod("openSheet").apply { isAccessible = true }.invoke(a)
        val dialog = ShadowDialog.getLatestDialog()
        val all = views(dialog.window!!.decorView)
        val back = all.single { it.contentDescription == "Rewind 30 seconds" }
        val forward = all.single { it.contentDescription == "Forward 30 seconds" }
        position(p, 110.0); back.performClick(); expect(p, 80.0)
        position(p, 95.0); forward.performClick(); expect(p, 125.0)
        forward.performClick(); expect(p, 150.0)
        forward.performClick(); expect(p, 150.0)
        position(p, 10.0); back.performClick(); expect(p, 0.0)
        back.performClick(); expect(p, 0.0)
        position(p, 40.0); forward.performClick(); expect(p, 70.0)
        back.performClick(); expect(p, 40.0)
        p.playWhenReady = true
        position(p, 110.0); back.performClick(); expect(p, 80.0, true)
        position(p, 95.0); forward.performClick(); expect(p, 125.0, true)
        dialog.dismiss()
    }

    @Test fun remoteControllerCommandsUseTheSameRouteAndKeepPlayIntentAndSpeed() = withSession { _, p, remote ->
        assertTrue(remote.isCommandAvailable(Player.COMMAND_SEEK_BACK))
        assertTrue(remote.isCommandAvailable(Player.COMMAND_SEEK_FORWARD))
        for (play in listOf(false, true)) {
            p.playWhenReady = play
            position(p, 110.0); remote.seekBack(); expect(p, 80.0, play)
            position(p, 95.0); remote.seekForward(); expect(p, 125.0, play)
            remote.seekBack(); expect(p, 95.0, play)
            remote.seekBack(); expect(p, 65.0, play)
            position(p, 140.0); remote.seekForward(); expect(p, 150.0, play)
            position(p, 5.0); remote.seekBack(); expect(p, 0.0, play)
        }
    }

    @Test fun sameTitleFromAnEarlierGenerationCannotSkipTheCurrentBook() = withSession { _, p, remote ->
        position(p, 110.0)
        val staleItems = (0 until p.mediaItemCount).map(p::getMediaItemAt)
        val oldScope = Abs.nowScope!!
        Abs.logout()
        login()
        val currentScope = Abs.scope(playback = true)
        assertNotEquals(oldScope.generation, currentScope.generation)
        Abs.bindPlayback(book, currentScope)
        // Logout correctly clears the live queue. Reintroduce stale items to test skip authorization.
        p.setMediaItems(staleItems, 1, 10_000)
        // A newly bound identical title must not authorize the old service playlist.
        p.seekBack()
        p.seekForward()
        p.seekToPrevious()
        assertEquals(1, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        // On the first file a raw next would jump to the second.
        p.setMediaItems(staleItems, 0, 10_000)
        p.seekToNext()
        p.seekToNextMediaItem()
        assertEquals(0, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        // Exercise the asynchronous controller path too, after account cleanup settles.
        shadowOf(Looper.getMainLooper()).idle()
        p.setMediaItems(staleItems, 1, 10_000)
        drainUntil { remote.mediaItemCount == 2 && remote.currentMediaItemIndex == 1 }
        remote.seekBack()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        assertEquals(1.5f, p.playbackParameters.speed, 0f)
    }

    @Test fun authorizedExistingQueueStillSkipsWhileReauthenticationIsPending() = withSession { _, p, remote ->
        val captured = Abs.nowScope
        Abs.requireLogin()
        assertTrue(Abs.loginPending)
        assertEquals(captured, Abs.nowScope)
        position(p, 110.0); remote.seekBack(); expect(p, 80.0)
        position(p, 95.0); remote.seekForward(); expect(p, 125.0)
    }

    @Test fun staleBookOrEmptyPlaylistCannotSeekAnotherTitle() = withSession { _, p, _ ->
        // On the first file a raw next would jump to the second.
        position(p, 10.0)
        Abs.bindPlayback(Now("other", null, "Other", "", book.tracks), Abs.scope(playback = true))
        p.seekToNext()
        p.seekToNextMediaItem()
        assertEquals(0, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        Abs.bindPlayback(book, Abs.scope(playback = true))
        position(p, 110.0)
        Abs.bindPlayback(Now("other", null, "Other", "", book.tracks), Abs.scope(playback = true))
        p.seekBack()
        p.seekToPrevious()
        assertEquals(1, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        Abs.clearPlayback()
        p.seekForward()
        p.seekToPrevious()
        assertEquals(1, p.currentMediaItemIndex)
        assertEquals(10_000L, p.currentPosition)
        Abs.bindPlayback(book, Abs.scope(playback = true))
        p.clearMediaItems()
        p.seekBack()
        assertEquals(0, p.mediaItemCount)
    }

    @Test fun systemControlsShowAndSeekTheWholeBook() = withSession { _, p, remote ->
        position(p, 110.0)
        assertEquals(110_000L, p.currentPosition)
        assertEquals(150_000L, p.duration)
        drainUntil { remote.duration == 150_000L }
        // The platform session (shade, lock screen, Bluetooth) reads these same getters through Media3's PlayerWrapper,
        // and its scrubber arrives as seekTo(ms); Robolectric doesn't run the framework session, so a Media3 controller stands in.
        remote.seekTo(30_000)
        drainUntil { raw(p).currentMediaItemIndex == 0 && raw(p).currentPosition == 30_000L && remote.currentPosition == 30_000L }
        remote.seekTo(120_000)
        assertEquals(120_000L, remote.currentPosition) // masked in book time, not clamped to the file
        expect(p, 120.0)
        // The app seeks with an index too (available while a file prepares); the position still picks the file.
        remote.seekTo(0, 140_000)
        assertEquals(140_000L, remote.currentPosition)
        expect(p, 140.0)
        // The app starts a title at a book time.
        remote.setMediaItems(items, 1, 135_000)
        assertEquals(135_000L, remote.currentPosition)
        drainUntil { raw(p).currentMediaItemIndex == 1 && raw(p).currentPosition == 35_000L && remote.currentPosition == 135_000L }
    }

    // The headset/Bluetooth key route: Media3 handles ACTION_MEDIA_BUTTON in the session, the same as from the platform session.
    private fun press(key: Int) = listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).forEach {
        service.onStartCommand(Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(it, key)), 0, 1)
    }

    @Test fun previousAndNextSkipThirtySecondsInBookTime() = withSession { _, p, remote ->
        for (play in listOf(false, true)) {
            p.playWhenReady = play
            position(p, 110.0)
            // The last file has no next file, yet next is offered.
            for (command in listOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)) {
                assertTrue(p.isCommandAvailable(command))
                assertTrue(p.availableCommands.contains(command))
                assertTrue(remote.isCommandAvailable(command))
            }
            remote.seekToPrevious(); expect(p, 80.0, play)
            remote.seekToNext(); expect(p, 110.0, play)
            remote.seekToNext(); expect(p, 140.0, play)
            remote.seekToPreviousMediaItem(); expect(p, 110.0, play)
            remote.seekToNextMediaItem(); expect(p, 140.0, play)
            position(p, 95.0); remote.seekToNext(); expect(p, 125.0, play)
            position(p, 40.0); remote.seekToPrevious(); expect(p, 10.0, play)
            remote.seekToPrevious(); expect(p, 0.0, play)
        }
    }

    @Test fun headsetPreviousAndNextSkipThirtySeconds() = withSession { _, p, _ ->
        position(p, 110.0); press(KeyEvent.KEYCODE_MEDIA_PREVIOUS); expect(p, 80.0)
        press(KeyEvent.KEYCODE_MEDIA_NEXT); expect(p, 110.0)
        press(KeyEvent.KEYCODE_MEDIA_NEXT); expect(p, 140.0)
        position(p, 40.0); press(KeyEvent.KEYCODE_MEDIA_NEXT); expect(p, 70.0)
        press(KeyEvent.KEYCODE_MEDIA_PREVIOUS); expect(p, 40.0)
    }

    @Test fun singleFileBookPreviousDoesNotRestartIt() = withSession(
        Now("skip-single", null, "One file", "Fixture", listOf(Track("one", ".wav", 0, 100.0, 0.0)))) { _, p, remote ->
        position(p, 50.0)
        assertTrue(remote.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        press(KeyEvent.KEYCODE_MEDIA_PREVIOUS); expect(p, 20.0)
        press(KeyEvent.KEYCODE_MEDIA_NEXT); expect(p, 50.0)
        remote.seekToPrevious(); expect(p, 20.0)
        remote.seekToNext(); expect(p, 50.0)
    }

    @Test fun previousAndNextAreOfferedWhileAFilePreparesButNotOnAnEmptyQueue() = withSession { _, p, _ ->
        val all = listOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        // A new queue's placeholder timeline isn't seekable until the file prepares; skip() seeks by index meanwhile.
        p.setMediaItems(items, 1, 110_000)
        assertFalse(p.isCommandAvailable(Player.COMMAND_SEEK_BACK))
        for (command in all) {
            assertTrue(p.isCommandAvailable(command))
            assertTrue(p.availableCommands.contains(command))
        }
        // and lands in book time without waiting for it
        p.seekToNext(); expect(p, 140.0)
        p.setMediaItems(items, 1, 110_000)
        assertFalse(p.isCommandAvailable(Player.COMMAND_SEEK_BACK))
        p.seekToPrevious(); expect(p, 80.0)
        p.clearMediaItems()
        for (command in all) {
            assertFalse(p.isCommandAvailable(command))
            assertFalse(p.availableCommands.contains(command))
        }
    }
}
