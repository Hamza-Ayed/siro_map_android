/**
 * وظيفة الملف: كتالوج الأصوات المسجّلة ومشغّلها في حزمة أندرويد (نفس حزم siro_nav بفلاتر).
 * الملفات داخل الحزمة نفسها (assets/siro_nav/audio)، فلا تحتاج اتصالاً ولا مفتاحاً أثناء الرحلة.
 */
package com.siro.maps.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import org.json.JSONObject

enum class SiroNavVoiceGender(internal val folder: String) { MALE("ar"), FEMALE("ar_female") }

/** id -> file map read from the pack's manifest.json, with the other pack as fallback. */
class SiroNavVoiceCatalog(private val context: Context, val gender: SiroNavVoiceGender = SiroNavVoiceGender.FEMALE) {
    private val primary: Map<String, String> = load(gender)
    private val fallback: Map<String, String> =
        if (gender == SiroNavVoiceGender.FEMALE) load(SiroNavVoiceGender.MALE) else emptyMap()
    private val fallbackGender = SiroNavVoiceGender.MALE

    private fun load(g: SiroNavVoiceGender): Map<String, String> = try {
        val json = context.assets.open("$ROOT/${g.folder}/manifest.json").bufferedReader().use { it.readText() }
        val prompts = JSONObject(json).optJSONObject("prompts")
        val out = HashMap<String, String>()
        prompts?.keys()?.forEach { id -> out[id] = prompts.getJSONObject(id).getString("file") }
        out
    } catch (e: Exception) {
        emptyMap()
    }

    fun hasPrompt(id: String): Boolean = primary.containsKey(id) || fallback.containsKey(id)

    /** Asset path of the clip, or null when neither pack has it. */
    fun assetPath(id: String): String? {
        primary[id]?.let { return "$ROOT/${gender.folder}/$it" }
        fallback[id]?.let { return "$ROOT/${fallbackGender.folder}/$it" }
        return null
    }

    val size: Int get() = primary.size

    companion object {
        const val ROOT = "siro_nav/audio"
    }
}

/**
 * Plays clips one after another as a single announcement; a new call replaces the current one.
 * Uses the navigation-guidance audio usage so other audio is ducked, not stopped.
 */
class SiroNavVoicePlayer(private val context: Context, gender: SiroNavVoiceGender = SiroNavVoiceGender.FEMALE) {
    @Volatile
    var catalog: SiroNavVoiceCatalog = SiroNavVoiceCatalog(context, gender)
        private set

    private var player: MediaPlayer? = null
    private var generation = 0
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    fun setGender(gender: SiroNavVoiceGender) {
        catalog = SiroNavVoiceCatalog(context, gender)
    }

    /** Plays [ids] in order. Ids without a clip are skipped. */
    @Synchronized
    fun play(ids: List<String>) {
        stop()
        val paths = ids.mapNotNull { catalog.assetPath(it) }
        if (paths.isEmpty()) return
        val gen = ++generation
        requestFocus()
        playFrom(paths, 0, gen)
    }

    private fun playFrom(paths: List<String>, index: Int, gen: Int) {
        if (gen != generation || index >= paths.size) {
            if (gen == generation) abandonFocus()
            return
        }
        try {
            val afd = context.assets.openFd(paths[index])
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            mp.setOnCompletionListener {
                it.release()
                if (player === it) player = null
                playFrom(paths, index + 1, gen)
            }
            mp.setOnErrorListener { m, _, _ ->
                m.release()
                if (player === m) player = null
                playFrom(paths, index + 1, gen)
                true
            }
            mp.prepare()
            player = mp
            mp.start()
        } catch (e: Exception) {
            playFrom(paths, index + 1, gen)
        }
    }

    @Synchronized
    fun stop() {
        generation++
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        abandonFocus()
    }

    private fun requestFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .build()
        focusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }
}

/** One-call helper: pick the clip(s) for a step and play them (chained when a second maneuver is close). */
class SiroNavVoice(context: Context, gender: SiroNavVoiceGender = SiroNavVoiceGender.FEMALE) {
    private val player = SiroNavVoicePlayer(context, gender)

    fun setGender(gender: SiroNavVoiceGender) = player.setGender(gender)
    fun stop() = player.stop()

    /** Clip ids for [step] at [distanceMeters]; [followUp] is a maneuver within ~100 m after it. */
    fun clipIdsFor(step: RouteStep, distanceMeters: Double, priority: Int = 2, followUp: RouteStep? = null): List<String> {
        val lead = SiroNavVoiceClips.resolveClipId(
            step.maneuverSign, distanceMeters, priority, null, step.envNext, step.envVariant
        ) ?: return emptyList()
        val ids = mutableListOf(lead)
        if (followUp != null) {
            SiroNavVoiceClips.chainClipId(
                followUp.maneuverSign, null, followUp.envNext, followUp.envVariant, player.catalog::hasPrompt
            )?.let { ids.add(it) }
        }
        return ids
    }

    fun announce(step: RouteStep, distanceMeters: Double, priority: Int = 2, followUp: RouteStep? = null) {
        player.play(clipIdsFor(step, distanceMeters, priority, followUp))
    }
}
