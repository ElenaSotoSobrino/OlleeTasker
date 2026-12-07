package com.naate.olleetasker

import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.util.Log
import java.text.Normalizer
import java.util.concurrent.Executors

/**
 * Built-in music mode for the "YT Music" Forge watchface (ytMusicFace.js). Works without Tasker.
 *
 * The watch sends one of: info, playpause, next, previous, volume_up, volume_down.
 * This class runs the command on whichever app currently owns the phone's media session
 * (YouTube Music, Spotify, ...) and answers with the current track:
 *
 *   "H" + state + count + text   first message; state 1 = playing, 0 = paused, N = no player, E = error;
 *                                count = number of messages including this one
 *   "T" + index + text           follow-up text pieces (index 1, 2, 3)
 *
 * Every message is at most 20 bytes, one BLE write each. Any other watch message is ignored here
 * (and still goes to Tasker as before).
 */
object MusicBridge {
    private const val TAG = "OlleeMusic"
    private val COMMANDS = setOf("info", "playpause", "next", "previous", "volume_up", "volume_down")
    private const val MAX_TEXT = 71          // 17 characters in the header + 3 * 18 in follow-ups
    private const val SETTLE_MS = 900L       // time the player needs to switch track before we read it back

    // One command at a time, in order, off the Bluetooth threads.
    private val executor = Executors.newSingleThreadExecutor()

    /** Called for every message from the watch. Returns true if it was a music command. */
    fun handle(context: Context, address: String, text: String): Boolean {
        if (text !in COMMANDS) return false
        val app = context.applicationContext
        executor.execute {
            val reply = try {
                run(app, text)
            } catch (e: SecurityException) {
                Log.w(TAG, "Notification access missing")
                chunks("E", "")
            } catch (e: Exception) {
                Log.w(TAG, "Music command failed", e)
                chunks("E", "")
            }
            try {
                OlleeLink.send(app, address, reply.map { it.toByteArray(Charsets.ISO_8859_1) })
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't send music reply: ${e.message}")
            }
        }
        return true
    }

    /** Runs [cmd] and returns the reply messages for the watch. */
    private fun run(context: Context, cmd: String): List<String> {
        if (!MediaListener.granted(context)) return chunks("E", "")
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return chunks("E", "")
        // Android sorts sessions by priority: index 0 is the app the user is listening to.
        val controller = manager.getActiveSessions(MediaListener.component(context)).firstOrNull()
            ?: return chunks("N", "")

        if (cmd != "info") {
            val controls = controller.transportControls
            when (cmd) {
                "playpause" -> if (isPlaying(controller.playbackState)) controls.pause() else controls.play()
                "next" -> controls.skipToNext()
                "previous" -> controls.skipToPrevious()
                "volume_up", "volume_down" -> changeVolume(context, controller, cmd == "volume_up")
            }
            Thread.sleep(SETTLE_MS)
        }

        val state = if (isPlaying(controller.playbackState)) "1" else "0"
        val md = controller.metadata
        val title = clean(md?.getString(MediaMetadata.METADATA_KEY_TITLE))
        val artist = clean(md?.getString(MediaMetadata.METADATA_KEY_ARTIST))
            .ifEmpty { clean(md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)) }
        val text = listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" - ").ifEmpty { "?" }
        return chunks(state, text)
    }

    private fun isPlaying(p: PlaybackState?): Boolean = when (p?.state) {
        PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT, PlaybackState.STATE_SKIPPING_TO_PREVIOUS -> true
        else -> false
    }

    /** Changes the player's own volume if it has one (e.g. casting), otherwise the phone's media volume. */
    private fun changeVolume(context: Context, controller: MediaController, up: Boolean) {
        val dir = if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        val info = controller.playbackInfo
        if (info != null && info.volumeControl != VolumeProvider.VOLUME_CONTROL_FIXED) {
            controller.adjustVolume(dir, 0)
        } else {
            context.getSystemService(AudioManager::class.java)?.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
        }
    }

    /** Makes text displayable on the watch: German umlauts spelled out, other accents removed, only ASCII kept. */
    fun clean(s: String?): String {
        if (s == null) return ""
        val spelled = s.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
            .replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss")
            .replace('–', '-').replace('—', '-').replace('’', '\'')
        val ascii = Normalizer.normalize(spelled, Normalizer.Form.NFD).filter { it.code in 32..126 }
        return ascii.replace(Regex(" +"), " ").trim()
    }

    /** Splits the reply into 20-byte messages: header with up to 17 characters, then up to 3 pieces of 18. */
    fun chunks(state: String, fullText: String): List<String> {
        val text = fullText.take(MAX_TEXT)
        val rest = text.drop(17).chunked(18)
        return listOf("H$state${rest.size + 1}${text.take(17)}") +
            rest.mapIndexed { i, part -> "T${i + 1}$part" }
    }
}
