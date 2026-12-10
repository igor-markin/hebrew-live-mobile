package com.markin.hebrewlive

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The call history: one JSON file per call or microphone session, in the app's own files. No phone number is
 * written anywhere: the other side's name is looked up in the phone's call log when the screen shows it.
 */
class History(private val dir: File) {
    /** One card as the history keeps it. `side`: "other" (the other side of a call), "me", or "mic". */
    data class Line(val id: Int, val side: String, val at: Double, val he: String, val ru: String, val final: Boolean,
                    /** "he", or "ru" / "en": Russian or English speech; `orig` is what was heard then. */
                    val lang: String = "he", val orig: String = "",
                    /** The second translation after the call (0.19.1, the «second» model, MiLMMT-4B): empty until it is done. */
                    val ru2: String = "") {
        /** What was said, in its own language: the transcript's line. */
        val original: String get() = if (lang == "he") he.ifBlank { orig } else orig.ifBlank { if (lang == "ru") ru else "" }
    }
    /** What the phone said to Igor in Russian (0.24.4): the other side's card, or a menu item as said («девять — …»). */
    data class Voiced(val at: Double, val card: Int, val text: String)

    /** A button pressed in a call («Ты нажал 5: …»), at seconds from the start. */
    data class Press(val digit: Char, val label: String, val at: Double)

    class Session(
        val id: String,
        val kind: String,          // "call" or "mic"
        val startMs: Long,
        var endMs: Long = startMs,
        val lines: MutableList<Line> = mutableListOf(),
        val presses: MutableList<Press> = mutableListOf(),
        /** content:// or file:// of the recording; null when there is none (any more). */
        var recording: String? = null,
        /**
         * The second recording (0.24.4, Igor 06.12 «всё по дорожкам»): my microphone on the left, the Russian said to
         * me on the right. Null when there is none.
         */
        var recordingMe: String? = null,
        /** What the phone said to me in Russian, in order (0.24.4). */
        val voiced: MutableList<Voiced> = mutableListOf(),
        /** "both": left the other side, right me; "other": only the other side. */
        var sides: String = "other",
        /** Loudness of every quarter second, 0..100, per side, for the lanes on the call's screen. */
        var peaksOther: ByteArray = ByteArray(0),
        var peaksMe: ByteArray = ByteArray(0),
        /** My side was recognized and translated after the call. */
        var meDone: Boolean = false,
        /** The other side heard at all (loudest quarter second, dBFS), for the test call. */
        var loudestDb: Double = -90.0,
        /** The other side's gender (0.20.0): "m", "f" as the owner set it or the Hebrew showed it; "" not known. */
        var otherGender: String = "",
        /** The language of the talk: "auto" (Hebrew, with Russian and English found), or "he", "ru", "en" as the owner set it. */
        var lang: String = "auto",
        /** Where the transcript came from: "live" (during the call), "recording" (the whole recording, after it). */
        var transcript: String = "live",
        /** The language of the lines' translation (`Line.ru`): "ru", "en", "he"; "" when not translated. */
        var target: String = "ru",
        /** The translator's speed in this session (0.19.0), null for older calls or when nothing was translated. */
        var speed: Speed? = null,
        /** The model of the lines' `ru2` (0.19.1), "" before a second translation began. */
        var second: String = "",
        /** Every Hebrew line has its `ru2` from [second]. */
        var secondDone: Boolean = false,
        /** The second translation's speed and seconds, when it was done in one go. */
        var secondSpeed: Speed? = null,
        var secondSeconds: Double = 0.0,
        /** «Пробный звонок» (0.26.0): a call simulated from a file. */
        var sim: Boolean = false,
        /** «💾 Сохранить» after the call (10.12): the recording is kept past «Хранить записи», until deleted. */
        var kept: Boolean = false,
    ) {
        val seconds: Long get() = maxOf(0L, (endMs - startMs) / 1000)
        /** The first translated sentence of the other side: the list's second line. */
        val summary: String get() = lines.firstOrNull { it.side != "me" && it.ru.isNotBlank() }?.ru
            ?: lines.firstOrNull { it.side != "me" && it.original.isNotBlank() }?.original ?: ""

        fun toJson(): JSONObject = JSONObject().apply {
            put("id", id)
            put("kind", kind)
            put("start_ms", startMs)
            put("end_ms", endMs)
            put("recording", recording ?: JSONObject.NULL)
            recordingMe?.let { put("recording_me", it) }
            if (voiced.isNotEmpty()) put("voiced", JSONArray().apply {
                for (v in voiced) put(JSONObject().apply { put("at", v.at); put("card", v.card); put("text", v.text) })
            })
            put("sides", sides)
            put("me_done", meDone)
            put("loudest_db", loudestDb)
            put("lang", lang)
            if (sim) put("sim", true)
            if (kept) put("kept", true)
            if (otherGender.isNotEmpty()) put("other_gender", otherGender)
            put("transcript", transcript)
            put("target", target)
            speed?.let { put("speed", it.toJson()) }
            if (second.isNotEmpty()) { put("second", second); put("second_done", secondDone); put("second_seconds", secondSeconds) }
            secondSpeed?.let { put("second_speed", it.toJson()) }
            put("peaks_other", Base64.getEncoder().encodeToString(peaksOther))
            put("peaks_me", Base64.getEncoder().encodeToString(peaksMe))
            put("lines", JSONArray().apply {
                for (l in lines) put(JSONObject().apply {
                    put("id", l.id); put("side", l.side); put("at", l.at); put("he", l.he); put("ru", l.ru); put("final", l.final)
                    if (l.lang != "he") put("lang", l.lang)
                    if (l.orig.isNotEmpty()) put("orig", l.orig)
                    if (l.ru2.isNotEmpty()) put("ru2", l.ru2)
                })
            })
            put("presses", JSONArray().apply {
                for (p in presses) put(JSONObject().apply { put("digit", p.digit.toString()); put("label", p.label); put("at", p.at) })
            })
        }

        companion object {
            fun fromJson(o: JSONObject): Session {
                val s = Session(o.getString("id"), o.optString("kind", "call"), o.getLong("start_ms"), o.optLong("end_ms"))
                s.recording = if (o.isNull("recording")) null else o.optString("recording")
                s.recordingMe = o.optString("recording_me").ifEmpty { null }
                o.optJSONArray("voiced")?.let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let { s.voiced += Voiced(it.getDouble("at"), it.optInt("card"), it.getString("text")) }
                }
                s.sides = o.optString("sides", "other")
                s.meDone = o.optBoolean("me_done")
                s.loudestDb = o.optDouble("loudest_db", -90.0)
                s.lang = o.optString("lang", "auto")
                s.sim = o.optBoolean("sim")
                s.kept = o.optBoolean("kept")
                s.otherGender = o.optString("other_gender")
                s.transcript = o.optString("transcript", "live")
                s.target = o.optString("target", "ru")
                s.speed = Speed.fromJson(o.optJSONObject("speed"))
                s.second = o.optString("second")
                s.secondDone = o.optBoolean("second_done")
                s.secondSeconds = o.optDouble("second_seconds", 0.0)
                s.secondSpeed = Speed.fromJson(o.optJSONObject("second_speed"))
                s.peaksOther = decode(o.optString("peaks_other"))
                s.peaksMe = decode(o.optString("peaks_me"))
                o.optJSONArray("lines")?.let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        s.lines += Line(it.getInt("id"), it.getString("side"), it.getDouble("at"), it.getString("he"), it.getString("ru"),
                            it.optBoolean("final"), it.optString("lang", "he"), it.optString("orig"), it.optString("ru2"))
                    }
                }
                o.optJSONArray("presses")?.let { a ->
                    for (i in 0 until a.length()) a.getJSONObject(i).let {
                        s.presses += Press(it.getString("digit").first(), it.optString("label"), it.getDouble("at"))
                    }
                }
                return s
            }

            private fun decode(text: String): ByteArray = try {
                if (text.isEmpty()) ByteArray(0) else Base64.getDecoder().decode(text)
            } catch (_: Throwable) {
                ByteArray(0)
            }
        }
    }

    private val sessions = mutableListOf<Session>()

    init {
        dir.mkdirs()
        dir.listFiles { f -> f.name.endsWith(".json") }?.forEach { f ->
            runCatching { sessions += Session.fromJson(JSONObject(f.readText())) }
        }
        sessions.sortByDescending { it.startMs }
    }

    @Synchronized fun all(): List<Session> = sessions.toList()
    @Synchronized fun get(id: String): Session? = sessions.firstOrNull { it.id == id }

    @Synchronized
    fun save(s: Session) {
        if (sessions.none { it === s }) {
            sessions.removeAll { it.id == s.id }
            sessions += s
            sessions.sortByDescending { it.startMs }
        }
        val tmp = File(dir, "${s.id}.json.tmp")
        tmp.writeText(s.toJson().toString())
        tmp.renameTo(File(dir, "${s.id}.json"))
    }

    @Synchronized
    fun delete(id: String) {
        sessions.removeAll { it.id == id }
        File(dir, "$id.json").delete()
    }

    /** Sessions whose recording is older than `days`: the recording goes, the text stays. */
    @Synchronized
    fun expired(days: Int, now: Long = System.currentTimeMillis()): List<Session> =
        if (days <= 0) emptyList() else sessions.filter { it.recording != null && !it.kept && now - it.startMs > days * 86_400_000L }
}
