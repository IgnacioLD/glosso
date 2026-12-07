package com.glosso.app

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.HandlerThread
import com.glosso.shared.R

/**
 * Attributes for the short feedback cues: routed to the media stream so they
 * follow the media volume and honour silent/vibrate only like other media, not
 * the notification stream. The content type stays sonification because these
 * are cues, not music.
 */
fun feedbackAttributes(): AudioAttributes =
    AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

actual fun feedbackSoundPlayer(context: Context): FeedbackSoundPlayer = SoundPoolCues(context)

/**
 * The cues bundled as raw resources and played through SoundPool, which keeps
 * them decoded and low-latency. Every SoundPool call runs on one background
 * thread: building the pool, opening eight resources, play() and release() all
 * reach the audio server, which can stall long enough on a slow phone to ANR the
 * main thread. The load listener runs on that thread too (the creating looper),
 * so [ready] is only ever touched there.
 */
private class SoundPoolCues(context: Context) : FeedbackSoundPlayer {

    private val thread = HandlerThread("glosso-sounds").apply { start() }
    private val handler = Handler(thread.looper)
    private lateinit var pool: SoundPool
    private lateinit var ids: Map<FeedbackCue, Int>
    private val ready = mutableSetOf<Int>()

    init {
        val app = context.applicationContext
        handler.post {
            pool = SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(feedbackAttributes())
                .build()
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) ready += sampleId
            }
            ids = FeedbackCue.entries.associateWith { pool.load(app, it.resource, 1) }
        }
    }

    override fun play(cue: FeedbackCue) {
        handler.post {
            val id = ids[cue] ?: return@post
            if (id in ready) pool.play(id, 1f, 1f, 1, 0, 1f)
        }
    }

    override fun release() {
        handler.post {
            ready.clear()
            pool.release()
        }
        thread.quitSafely()
    }
}

/** Spelled out, not looked up by name, so resource shrinking keeps every file. */
private val FeedbackCue.resource: Int
    get() = when (this) {
        FeedbackCue.CORRECT -> R.raw.feedback_correct
        FeedbackCue.CORRECT_2 -> R.raw.feedback_correct_2
        FeedbackCue.CORRECT_3 -> R.raw.feedback_correct_3
        FeedbackCue.WRONG -> R.raw.feedback_wrong
        FeedbackCue.COMPLETE -> R.raw.feedback_complete
        FeedbackCue.PERFECT -> R.raw.feedback_perfect
        FeedbackCue.ACHIEVEMENT -> R.raw.feedback_achievement
        FeedbackCue.STREAK -> R.raw.feedback_streak
    }
