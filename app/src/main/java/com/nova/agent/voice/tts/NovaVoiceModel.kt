package com.nova.agent.voice.tts

/**
 * The voices the user can pick. [own] is a voice's index inside the model's `voice.bin`; a [blend] is
 * mixed on the phone from two of those. The names are saved in settings: never rename or reuse one.
 */
enum class SpeakingVoice(val title: String, val description: String, private val own: Int?, val blend: Blend? = null) {
    F1("Calm", "Female, slightly low, steady", 0),
    CALM_SOFT("Calm, softer", "Female, Calm mixed with Gentle", null, Blend(first = 0, second = 4, share = 0.6f)),
    CALM_CLEAR("Calm, clearer", "Female, Calm mixed with Clear", null, Blend(first = 0, second = 2, share = 0.6f)),
    CALM_BRIGHT("Calm, brighter", "Female, Calm with a cheerful touch", null, Blend(first = 0, second = 1, share = 0.6f)),
    CALM_FIRM("Calm, firmer", "Female, Calm with a confident touch", null, Blend(first = 0, second = 3, share = 0.6f)),
    CALM_DEEP("Calm, deeper", "Calm mixed with Warm, a lower voice", null, Blend(first = 0, second = 9, share = 0.55f)),
    M2("Deep", "Male, low, calm and serious", 6),
    M4("Easygoing", "Male, soft and friendly", 8),
    F3("Clear", "Female, announcer style", 2),
    F5("Gentle", "Female, soft-spoken", 4),
    M1("Lively", "Male, upbeat, clear", 5),
    M3("Confident", "Male, polished", 7),
    M5("Warm", "Male, soft-spoken", 9),
    ANDROID("Android voice", "The phone's own voice, no download", null);

    /** Index in the voice file Nova loads (the model's voices, then [blends]). Null = Android's voice. */
    val sid: Int? get() = if (blend == null) own else MODEL_VOICES + blends.indexOf(blend)

    companion object {
        const val MODEL_VOICES = 10
        val blends: List<Blend> by lazy { entries.mapNotNull { it.blend } }
    }
}

/**
 * The speaking voice Nova downloads: Supertone's Supertonic 3, exported to ONNX and int8-quantized
 * by the sherpa-onnx project. It reads letters rather than a pronunciation dictionary, so names
 * like Shruti or Koramangala are spoken instead of skipped. Pinned to one Hugging Face commit, and
 * every file is checked against its SHA-256 before it is used: sherpa-onnx exits the whole
 * process on a malformed model file.
 */
object NovaVoiceModel {
    data class File(val name: String, val bytes: Long, val sha256: String)

    const val REPO = "csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11"
    const val REVISION = "cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4"
    const val TITLE = "Supertonic 3 (int8)"

    val DURATION = File("duration_predictor.int8.onnx", 3_700_147, "c3eb91414d5ff8a7a239b7fe9e34e7e2bf8a8140d8375ffb14718b1c639325db")
    val TEXT_ENCODER = File("text_encoder.int8.onnx", 36_416_150, "c7befd5ea8c3119769e8a6c1486c4edc6a3bc8365c67621c881bbb774b9902ff")
    val ESTIMATOR = File("vector_estimator.int8.onnx", 78_400_833, "20cd86fa5c6effedfda0e7cffe5b0569ca401c440a0c3a1d72bf39286c0db3fd")
    val VOCODER = File("vocoder.int8.onnx", 25_991_073, "e923d60f53f95eb1ce235f1dc33ec56d9c057823c96fa6f8acf98f32b0da6152")
    val CONFIG = File("tts.json", 8_253, "42078d3aef1cd43ab43021f3c54f47d2d75ceb4e75f627f118890128b06a0d09")
    val INDEXER = File("unicode_indexer.bin", 262_144, "8402ca48e5189a8950138580b0fff64db6f072f24ac07cd54ba8b2fbb9883b30")
    val VOICES = File("voice.bin", 517_168, "67d5209b0ee8ce6c74105ffbe12fe6a7628aea3b4ba2fcb308a4a67938a93ce8")

    /** [VOICES] plus the mixed voices; made on the phone each time the model loads. */
    const val MIXED_VOICES = "voice-mixed.bin"

    val FILES = listOf(DURATION, TEXT_ENCODER, ESTIMATOR, VOCODER, CONFIG, INDEXER, VOICES)
    val totalBytes: Long = FILES.sumOf { it.bytes }

    /** Folder name under noBackupFilesDir; includes the revision so a future model never mixes files. */
    val folder = "supertonic-3-int8-${REVISION.take(8)}"

    fun url(file: File) = "https://huggingface.co/$REPO/resolve/$REVISION/${file.name}"
}
