package com.nova.agent.voice.stt

/**
 * The speech model Nova downloads: NVIDIA Parakeet TDT 110M (English, CC BY 4.0), exported and
 * int8-quantized by the sherpa-onnx project. Chosen by measuring (README, "Listening"): it gets
 * Indian and American English right far more often than the Whisper tiny.en it replaces, whispers
 * too, and is small enough to load while the user is still talking.
 *
 * Every file is checked against its SHA-256 before it is used, so it doesn't matter which of the
 * [SOURCES] delivers it, and a changed or tampered file is rejected.
 */
object ListenModel {
    data class File(val name: String, val bytes: Long, val sha256: String)
    /** A Hugging Face copy, pinned to one commit. */
    data class Source(val repo: String, val revision: String)

    const val TITLE = "Parakeet 110M (int8)"

    val ENCODER = File("encoder.int8.onnx", 131_113_202, "0f35509ddeb9b39002fb077d979a9fe74f06eb0bc4dd5c34f512f82e5111d657")
    val DECODER = File("decoder.int8.onnx", 3_955_863, "f7c331c5504c2e593c76ed22b728e3f554af6c4a383dde862e719ced08b1da19")
    val JOINER = File("joiner.int8.onnx", 1_411_403, "bf7dff69e9f2cdbe9943d70da358f38b361c115ba0105bae7e908e0d6ec782f6")
    val TOKENS = File("tokens.txt", 9_953, "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10")

    val FILES = listOf(TOKENS, JOINER, DECODER, ENCODER)
    val totalBytes: Long = FILES.sumOf { it.bytes }

    val SOURCES = listOf(
        Source("akm9191/sherpa-onnx-parakeet-tdt-110m-int8", "c15c8bf5d4d9b189fb45b423b285a2dffae39064"),
        Source("krut42/voice-parakeet-tdt-110m-en-int8", "d5b332d3956a2cae93c092425e7c7d3418be5361"),
    )

    /** Folder name under the app's models folder; includes the hash so a future model never mixes files. */
    val folder = "parakeet-110m-int8-${ENCODER.sha256.take(8)}"

    fun url(file: File, source: Source) = "https://huggingface.co/${source.repo}/resolve/${source.revision}/${file.name}"
}
