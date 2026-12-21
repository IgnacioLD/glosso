package com.glosso.engine.phonetics

import com.glosso.engine.g2p.CmuDictG2P
import com.glosso.engine.model.FluencyMeasuresModel
import com.glosso.engine.model.FluencyObservationCode
import com.glosso.engine.model.PauseLocationModel
import com.glosso.engine.model.SentenceFluencyModel
import java.io.File
import java.util.Base64
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The sentence-fluency probe on the course's own recordings: the same sentence
 * at normal and slow speed, silence spliced inside a word group, at a phrase
 * boundary and inside a word, the final contour of questions and statements,
 * added noise and clipping, and very short lines.
 *
 * Skips unless `GLOSSO_FLUENCY_MANIFEST` points at a JSON list of
 * `{id, level, text, kind, tags, wav, slow}` (16 kHz mono WAVs) and the model
 * assets are present. `GLOSSO_FLUENCY_REPORT` is a directory for the raw rows.
 */
class SentenceFluencyProbeTest {

    private class Clip(val id: String, val level: String, val text: String, val kind: String, val tags: Set<String>, val wav: File, val slow: File?)
    private class Take(val ipa: String, val analysis: AudioAnalysis, val measures: FluencyMeasuresModel)

    @Test
    fun `sentence fluency on course recordings`() {
        val manifest = System.getenv("GLOSSO_FLUENCY_MANIFEST")?.let(::File)
        val model = File(System.getenv("GLOSSO_MODEL") ?: "../data/assets/wav2vec2_phoneme_int8_dyn_pertensor.onnx")
        val vocab = File(System.getenv("GLOSSO_VOCAB") ?: "../data/assets/phoneme_vocab.json")
        val cmudict = File(System.getenv("GLOSSO_CMUDICT") ?: "../data/assets/cmudict.dict")
        if (manifest?.isFile != true || !model.isFile || !vocab.isFile || !cmudict.isFile) {
            println("Sentence fluency probe skipped: set GLOSSO_FLUENCY_MANIFEST and the model assets")
            return
        }
        val clips = Json.parseToJsonElement(manifest.readText()).jsonArray.map { e ->
            val o = e.jsonObject
            fun s(key: String) = o[key]?.jsonPrimitive?.takeIf { it.isString }?.content
            Clip(s("id")!!, s("level")!!, s("text")!!, s("kind")!!, o.getValue("tags").jsonArray.map { it.jsonPrimitive.content }.toSet(), File(s("wav")!!), s("slow")?.let(::File))
        }
        val recognizer = Wav2Vec2PhonemeRecognizer(model, vocab)
        recognizer.initialize()
        val g2p = CmuDictG2P.fromLines(cmudict.readLines())
        val rows = StringBuilder("id\tlevel\tkind\tcondition\tstatus\tband\tconfidence\tsyllables\tspeech_rate\tarticulation_rate\tptr\tmlr\tpauses\tnpvi\tpitch_range\tfinal_change\tfinal_level\tfinal\tsnr\talignment\tobservations\ttext\n")

        fun take(wav: ByteArray, text: String, ipa: String): Take? {
            val analysis = recognizer.analyze(Base64.getEncoder().encodeToString(wav), ipa) ?: return null
            val measures = SentenceFluency.measure(text, ipa, analysis.timings ?: return null, analysis.pcm ?: return null, analysis.sampleRate) ?: return null
            return Take(ipa, analysis, measures)
        }
        fun assess(clip: Clip, t: Take, reference: FluencyMeasuresModel?, condition: String): SentenceFluencyModel {
            val a = SentenceFluency.assess(clip.text, t.ipa, t.analysis.timings!!, t.analysis.pcm!!, t.analysis.sampleRate, clip.level, reference = reference)
            val m = t.measures
            rows.append(
                listOf(
                    clip.id, clip.level, clip.kind, condition, a.status, a.band, m.confidence, m.syllables, m.speechRate, m.articulationRate,
                    m.phonationTimeRatio, m.meanLengthOfRun, m.pauses.joinToString(",") { "${it.location}@${it.wordIndex}:${it.durationMs}" }, m.rhythmNpvi,
                    m.pitchRangeSemitones, m.finalPitchChangeSemitones, m.finalPitchLevelSemitones, m.finalPitch, m.snrDb, m.alignmentConfidence,
                    a.observations.joinToString(",") { "${it.code}@${it.wordIndex}" }, clip.text,
                ).joinToString("\t") + "\n",
            )
            return a
        }
        fun summary(name: String, all: List<SentenceFluencyModel>) {
            val bands = all.groupingBy { it.band?.name ?: it.status.name }.eachCount().toSortedMap()
            val codes = all.flatMap { it.observations }.groupingBy { it.code }.eachCount().toSortedMap()
            println("FLUENCY|$name|n=${all.size}|$bands|with_observation=${all.count { it.observations.isNotEmpty() }}|$codes|confidence=${fmt(all.map { it.confidence.toDouble() }.average())}")
        }
        fun median(values: List<Float?>): String = values.filterNotNull().sorted().let { if (it.isEmpty()) "-" else fmt(it[it.size / 2].toDouble()) }
        fun measuresLine(name: String, ms: List<FluencyMeasuresModel>) = println(
            "FLUENCY|$name|n=${ms.size}|median speech_rate=${median(ms.map { it.speechRate })} articulation_rate=${median(ms.map { it.articulationRate })} " +
                "ptr=${median(ms.map { it.phonationTimeRatio })} mlr=${median(ms.map { it.meanLengthOfRun })} npvi=${median(ms.map { it.rhythmNpvi })} " +
                "pitch_range=${median(ms.map { it.pitchRangeSemitones })} total_ms=${median(ms.map { it.totalMs.toFloat() })} " +
                "pauses_per_clip=${fmt(ms.map { it.pauses.size }.average())} alignment=${median(ms.map { it.alignmentConfidence })} snr=${median(ms.map { it.snrDb })}",
        )

        try {
            val takes = LinkedHashMap<Clip, Take>()
            for (clip in clips) take(clip.wav.readBytes(), clip.text, g2p.phonemize(clip.text))?.let { takes[clip] = it }
            println("FLUENCY|aligned|${takes.size} of ${clips.size} clips")

            // Very short lines: nothing to measure.
            summary("short", takes.filter { "short" in it.key.tags }.map { (c, t) -> assess(c, t, null, "short") })

            // Natural recordings on their own: a native reading should flow and draw no observation.
            val long = takes.filter { "short" !in it.key.tags }
            for (level in listOf("A1", "A2", "B1", "B2", "C1")) {
                summary("normal_no_reference_$level", long.filter { it.key.level == level }.map { (c, t) -> assess(c, t, null, "normal") })
            }

            // The same sentence read slowly, judged against the normal reading.
            val pairs = takes.filter { it.key.slow != null }.mapNotNull { (c, t) -> take(c.slow!!.readBytes(), c.text, t.ipa)?.let { Triple(c, t, it) } }
            measuresLine("speed_1", pairs.map { it.second.measures })
            measuresLine("speed_0.75", pairs.map { it.third.measures })
            val ratios = pairs.map { it.third.measures.articulationRate / it.second.measures.articulationRate }.sorted()
            println("FLUENCY|slow/normal articulation rate|min=${fmt(ratios.first().toDouble())} median=${fmt(ratios[ratios.size / 2].toDouble())} max=${fmt(ratios.last().toDouble())} slower=${ratios.count { it < 1f }}/${ratios.size}")
            println("FLUENCY|slow/normal speech rate lower in ${pairs.count { it.third.measures.speechRate < it.second.measures.speechRate }}/${pairs.size}, total time longer in ${pairs.count { it.third.measures.totalMs > it.second.measures.totalMs }}/${pairs.size}")
            summary("slow_vs_normal_reference", pairs.map { (c, n, s) -> assess(c, s, n.measures, "slow") })
            summary("slow_no_reference", pairs.map { (c, _, s) -> assess(c, s, null, "slow_noref") })

            // Silence spliced into a natural recording, judged against the untouched one.
            val spliceable = long.filter { (c, t) -> t.measures.pauses.isEmpty() && SentenceFluency.phraseBreaks(c.text, t.measures.words) != null }.entries.take(150).associate { it.key to it.value }
            for ((name, expected) in listOf("phrase" to FluencyObservationCode.PAUSE_INSIDE_PHRASE, "boundary" to null, "word" to FluencyObservationCode.PAUSE_INSIDE_WORD)) {
                var n = 0
                var located = 0
                var correct = 0
                val results = ArrayList<SentenceFluencyModel>()
                for ((clip, t) in spliceable) {
                    val (phone, word) = splicePoint(name, clip.text, t) ?: continue
                    val spliced = take(splice(t.analysis, phone), clip.text, t.ipa) ?: continue
                    val a = assess(clip, spliced, t.measures, "splice_$name")
                    n++
                    val wanted = when (name) {
                        "phrase" -> PauseLocationModel.WITHIN_PHRASE
                        "boundary" -> PauseLocationModel.PHRASE_BOUNDARY
                        else -> PauseLocationModel.WITHIN_WORD
                    }
                    if (spliced.measures.pauses.any { it.location == wanted && it.wordIndex == word }) located++
                    val pauseObservations = a.observations.filter { it.code == FluencyObservationCode.PAUSE_INSIDE_PHRASE || it.code == FluencyObservationCode.PAUSE_INSIDE_WORD }
                    if (if (expected == null) pauseObservations.isEmpty() else pauseObservations.any { it.code == expected && it.wordIndex == word }) correct++
                    results += a
                }
                println("FLUENCY|splice_$name|n=$n|pause located at the splice=$located|observation as expected=$correct")
                summary("splice_$name", results)
            }

            // Final contour by sentence type.
            for (kind in listOf("statement", "yn", "wh")) {
                val set = long.filter { it.key.kind == kind && kind in it.key.tags }
                println("FLUENCY|final_contour_$kind|n=${set.size}|${set.values.groupingBy { it.measures.finalPitch?.name ?: "UNREAD" }.eachCount().toSortedMap()}")
            }

            // Degraded audio, judged against the clean recording: confidence must fall and nothing new may be observed.
            val sample = long.entries.filter { it.value.measures.confidence >= 0.99f }.take(80)
            for (snr in listOf(30, 20, 10, 5, 0)) {
                val random = Random(snr)
                summary("noise_${snr}dB", sample.mapNotNull { (c, t) ->
                    val pcm = t.analysis.pcm!!
                    val sigma = SpeechGate.rms(pcm) / Math.pow(10.0, snr / 20.0)
                    take(pcm16Wav(FloatArray(pcm.size) { (pcm[it] + sigma * gaussian(random)).toFloat() }, 16_000), c.text, t.ipa)?.let { assess(c, it, t.measures, "noise_$snr") }
                })
            }
            for (gain in listOf(4f, 10f)) {
                summary("clipped_x${gain.toInt()}", sample.mapNotNull { (c, t) ->
                    val pcm = t.analysis.pcm!!
                    val peak = pcm.maxOf { kotlin.math.abs(it) }
                    take(pcm16Wav(FloatArray(pcm.size) { (pcm[it] / peak * gain).coerceIn(-1f, 1f) }, 16_000), c.text, t.ipa)?.let { assess(c, it, t.measures, "clip_$gain") }
                })
            }
        } finally {
            recognizer.close()
            System.getenv("GLOSSO_FLUENCY_REPORT")?.let { File(it, "rows.tsv").writeText(rows.toString()) }
        }
    }

    /** The phone a splice goes in front of and the word index the pause should be reported at. */
    private fun splicePoint(kind: String, text: String, take: Take): Pair<Int, Int>? {
        val words = PhoneticComparator.referenceWords(take.ipa)
        val breaks = SentenceFluency.phraseBreaks(text, words.size) ?: return null
        val firstPhone = words.runningFold(0) { acc, w -> acc + w.size }
        return when (kind) {
            // The gap furthest from any punctuation.
            "phrase" -> (0 until words.size - 1).filter { !breaks[it] }
                .maxByOrNull { gap -> (0 until words.size).filter { breaks[it] }.minOf { kotlin.math.abs(it - gap) } }
                ?.let { firstPhone[it + 1] to it }
            "boundary" -> (0 until words.size - 1).firstOrNull { breaks[it] }?.let { firstPhone[it + 1] to it }
            else -> words.indices.filter { words[it].size >= 5 }.maxByOrNull { words[it].size }?.let { firstPhone[it] + words[it].size / 2 to it }
        }
    }

    private fun splice(analysis: AudioAnalysis, phone: Int): ByteArray {
        val pcm = analysis.pcm!!
        val cut = (analysis.timings!![phone].startMs * analysis.sampleRate / 1000).coerceIn(0, pcm.size)
        val gap = SPLICE_MS * analysis.sampleRate / 1000
        return pcm16Wav(pcm.copyOfRange(0, cut) + FloatArray(gap) + pcm.copyOfRange(cut, pcm.size), analysis.sampleRate)
    }

    private fun gaussian(random: Random): Double =
        kotlin.math.sqrt(-2.0 * kotlin.math.ln(1.0 - random.nextDouble())) * kotlin.math.cos(2.0 * Math.PI * random.nextDouble())

    private fun fmt(v: Double) = String.format(Locale.ROOT, "%.2f", v)

    private companion object {
        const val SPLICE_MS = 600
    }
}
