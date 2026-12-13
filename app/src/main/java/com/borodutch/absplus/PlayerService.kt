package com.borodutch.absplus

import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import com.google.common.util.concurrent.Futures
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** Session commands (full player, notification and remote controllers) share book-relative skips.
 * ExoPlayer's default seekBack/seekForward stop at the current media item's boundaries.
 * While the queue is the bound book's files, every position and duration it reports, and the position given to seekTo
 * and setMediaItems(items, i, ms), is book time (which picks the file), so the system controls (shade, lock screen,
 * Bluetooth) show the whole book rather than the current file.
 */
internal class BookPlayer(player: Player) : ForwardingPlayer(player) {
    private fun book(): Now? {
        val n = Abs.now ?: return null
        val s = Abs.nowScope ?: return null
        return n.takeIf { mediaItemCount == it.tracks.size && currentMediaItem?.mediaId == Abs.mediaId(it, s, currentMediaItemIndex) }
    }
    private fun start(n: Now) = (n.tracks[currentMediaItemIndex].start * 1000).toLong()
    private fun inBook(ms: Long) = book()?.let { if (ms == C.TIME_UNSET) ms else ms + start(it) } ?: ms

    override fun getCurrentPosition() = inBook(super.getCurrentPosition())
    override fun getContentPosition() = inBook(super.getContentPosition())
    override fun getBufferedPosition() = inBook(super.getBufferedPosition())
    override fun getContentBufferedPosition() = inBook(super.getContentBufferedPosition())
    override fun getDuration() = book()?.let { (it.duration * 1000).toLong() } ?: super.getDuration()
    override fun getContentDuration() = book()?.let { (it.duration * 1000).toLong() } ?: super.getContentDuration()

    override fun seekTo(positionMs: Long) {
        val n = book() ?: return super.seekTo(positionMs)
        val (i, ms) = n.at(positionMs.coerceAtLeast(0) / 1000.0)
        super.seekTo(i, ms)
    }

    // The app seeks with an index: unlike seekTo(ms), that command is available while the current file is still preparing.
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        val n = book() ?: return super.seekTo(mediaItemIndex, positionMs)
        if (positionMs == C.TIME_UNSET) return super.seekTo(mediaItemIndex, positionMs)
        val (i, ms) = n.at(positionMs.coerceAtLeast(0) / 1000.0)
        super.seekTo(i, ms)
    }

    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        val n = Abs.now
        val s = Abs.nowScope
        if (n == null || s == null || startPositionMs == C.TIME_UNSET || mediaItems.size != n.tracks.size ||
            mediaItems.withIndex().any { (i, it) -> it.mediaId != Abs.mediaId(n, s, i) }) return super.setMediaItems(mediaItems, startIndex, startPositionMs)
        val (i, ms) = n.at(startPositionMs.coerceAtLeast(0) / 1000.0)
        super.setMediaItems(mediaItems, i, ms)
    }

    override fun seekBack() = skip(-seekBackIncrement)
    override fun seekForward() = skip(seekForwardIncrement)

    // Previous/next (shade, lock screen, Bluetooth, headset buttons) skip 30 s like iOS instead of jumping files or
    // restarting a single-file book. They are offered whenever the queue isn't empty: also on the last file, and while a
    // streamed file still prepares (seek back/forward are not, but skip() seeks by index).
    override fun seekToPrevious() = seekBack()
    override fun seekToPreviousMediaItem() = seekBack()
    override fun seekToNext() = seekForward()
    override fun seekToNextMediaItem() = seekForward()

    private val previousNext = intArrayOf(Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
    private fun skips(c: Player.Commands) = c.buildUpon().removeAll(*previousNext)
        .apply { if (c.contains(Player.COMMAND_SEEK_TO_PREVIOUS)) addAll(*previousNext) }.build()
    override fun getAvailableCommands() = skips(super.getAvailableCommands())
    override fun isCommandAvailable(command: Int) =
        super.isCommandAvailable(if (command in previousNext) Player.COMMAND_SEEK_TO_PREVIOUS else command)

    // Listeners (the session's media3 controllers, including the notification's) get the same command set. A Proxy
    // forwards every callback, also ones Media3 adds later (Kotlin's `by` drops Java default methods); it matches the
    // Commands argument by type, not by a method name R8 may rename.
    private val listeners = java.util.IdentityHashMap<Player.Listener, Player.Listener>()
    override fun addListener(listener: Player.Listener) {
        val mapped = Proxy.newProxyInstance(Player.Listener::class.java.classLoader, arrayOf(Player.Listener::class.java)) { proxy, method, args ->
            if (method.declaringClass == Any::class.java) when (method.name) {
                "equals" -> proxy === args?.get(0)
                "hashCode" -> System.identityHashCode(proxy)
                else -> "BookPlayer listener"
            } else try {
                method.invoke(listener, *(args ?: emptyArray()).map { if (it is Player.Commands) skips(it) else it }.toTypedArray())
            } catch (e: InvocationTargetException) { throw e.targetException }
        } as Player.Listener
        synchronized(listeners) { if (listeners.putIfAbsent(listener, mapped) == null) super.addListener(mapped) }
    }
    override fun removeListener(listener: Player.Listener) =
        super.removeListener(synchronized(listeners) { listeners.remove(listener) } ?: listener)

    private fun skip(deltaMs: Long) {
        val captured = Abs.nowScope ?: return
        Abs.ifCurrent(captured) {
            val n = Abs.now ?: return@ifCurrent
            // Reject a pending title/account switch until its scoped playlist arrives.
            if (n.tracks.isEmpty() || mediaItemCount != n.tracks.size ||
                currentMediaItem?.mediaId != Abs.mediaId(n, captured, currentMediaItemIndex)) return@ifCurrent
            val target = (Abs.pos(this, n) + deltaMs / 1000.0).coerceIn(0.0, n.duration)
            val (i, ms) = n.at(target)
            super.seekTo(i, ms)
        }
    }
}

class PlayerService : MediaSessionService() {
    companion object {
        @Volatile private var active: PlayerService? = null
        fun invalidateSession() {
            val service = active ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) service.checkQueue()
            else service.h.post { service.checkQueue() }
        }
    }

    private var queueEpoch = -1L
    private fun checkQueue() {
        val player = session?.player ?: return
        if (queueEpoch != Abs.scope(playback = true).generation || Abs.me == null) {
            // Keep the old epoch while stop callbacks fire: never push the old queue as the new user.
            player.stop()
            player.clearMediaItems()
            queueEpoch = Abs.scope(playback = true).generation
        }
    }
    private var session: MediaSession? = null
    private val accountChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key == "me" || key == "server") h.post {
            session?.player?.let { player ->
                val captured = Abs.nowScope
                val n = Abs.now
                if (captured == null || n == null || player.currentMediaItem?.mediaId != Abs.mediaId(n, captured, player.currentMediaItemIndex)) {
                    player.stop()
                    player.clearMediaItems()
                }
            }
        }
    }
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            session?.player?.let { if (it.isPlaying) sync(it) }
            h.postDelayed(this, 20_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Abs.init(this)
        queueEpoch = Abs.scope(playback = true).generation
        active = this
        // token is resolved per request on the loader thread, so it gets refreshed when it expires mid-book
        val http = DataSource.Factory { SessionDataSource() }
        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http)))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        player.addListener(progressListener(player))
        session = MediaSession.Builder(this, BookPlayer(player))
            .setCallback(object : MediaSession.Callback {
                override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, items: List<MediaItem>) =
                    Futures.immediateFuture(if (Abs.me == null || Abs.loginPending) emptyList() else items.filter {
                        it.localConfiguration?.customCacheKey == Abs.scope(playback = true).generation.toString()
                    })
            })
            .setSessionActivity(PendingIntent.getActivity(this, 0, Intent(this, Main::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        Abs.p.registerOnSharedPreferenceChangeListener(accountChanged)
        h.post(tick)
    }

    // Shared by app controls and notification/headset play commands. Preparing a paused
    // restore never emits playing=true, so only actual playback clears a finished title.
    internal fun progressListener(player: Player) = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            if (playing) sync(player, intentionalPlayback = true)
            else if (player.playbackState != Player.STATE_ENDED) {
                sync(player)
                // ExoPlayer reports pause from its masked state, whose position can trail what the
                // playback thread rendered before applying it. Checkpoint again once it has.
                (player as? ExoPlayer)?.let { exo ->
                    val masked = exo.currentPosition
                    exo.createMessage { _, _ ->
                        if (!exo.isPlaying && exo.playbackState != Player.STATE_ENDED && exo.currentPosition != masked) sync(exo)
                    }.setLooper(exo.applicationLooper).send()
                }
            }
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                sync(player, true)
                h.post { playNext(player) }
            }
        }
    }

    /** A finished podcast episode rolls straight on to the next one, from the phone when it's downloaded. */
    private fun playNext(p: Player) {
        if (p.playbackState != Player.STATE_ENDED) return
        val captured = Abs.nowScope ?: return
        Abs.ifCurrent(captured) {
            val n = Abs.now ?: return@ifCurrent
            if (p.currentMediaItem?.mediaId != Abs.mediaId(n, captured, p.currentMediaItemIndex)) return@ifCurrent
            val next = Abs.nextEpisode(n, captured, online()) ?: return@ifCurrent
            val t = Abs.localPos(next, captured)?.time ?: 0.0
            Abs.bindPlayback(next, captured)
            Abs.saveNow(next)
            Abs.addHistory(next)
            val (i, ms) = next.at(if (t > next.duration - 5) 0.0 else t)
            p.setMediaItems(Abs.mediaItems(next, captured), i, ms)
            p.prepare()
            p.play()
        }
    }

    private fun online() = getSystemService(ConnectivityManager::class.java)?.let {
        it.getNetworkCapabilities(it.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } == true

    private fun sync(p: Player, finished: Boolean = false, intentionalPlayback: Boolean = false) {
        // The bound scope remains authorized while reauthentication is pending.
        val captured = Abs.nowScope ?: return
        Abs.ifCurrent(captured) {
            val n = Abs.now ?: return@ifCurrent
            // A queue of another file count (the server's files changed, the new queue not set yet) has no book time.
            if (p.mediaItemCount != n.tracks.size || p.currentMediaItem?.mediaId != Abs.mediaId(n, captured, p.currentMediaItemIndex)) return@ifCurrent
            val pos = if (finished) n.duration else Abs.pos(p, n)
            Abs.push(n, pos, finished, intentionalPlayback)
            if (finished && n.ep == null) RatingPrompt.finished(this)
        }
    }

    override fun onGetSession(info: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        if (active === this) active = null
        Abs.p.unregisterOnSharedPreferenceChangeListener(accountChanged)
        h.removeCallbacksAndMessages(null)
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }
}
