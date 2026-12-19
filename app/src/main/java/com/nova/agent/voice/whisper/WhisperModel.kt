package com.nova.agent.voice.whisper

/**
 * The Whisper model Nova downloads: OpenAI Whisper tiny.en, exported to ONNX and int8-quantized
 * by the sherpa-onnx project. Pinned to one Hugging Face commit, and every file is checked
 * against its SHA-256 before it is used, so a changed or tampered file is rejected.
 */
object WhisperModel {
    data class File(val name: String, val bytes: Long, val sha256: String)

    const val REPO = "csukuangfj/sherpa-onnx-whisper-tiny.en"
    const val REVISION = "d026532c022fa99fd789d6b32446a1df7b6bfc43"
    const val TITLE = "Whisper tiny.en (int8)"

    val ENCODER = File("tiny.en-encoder.int8.onnx", 12_937_772, "0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6")
    val DECODER = File("tiny.en-decoder.int8.onnx", 89_853_865, "06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527")
    val TOKENS = File("tiny.en-tokens.txt", 835_554, "306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930")

    val FILES = listOf(ENCODER, DECODER, TOKENS)
    val totalBytes: Long = FILES.sumOf { it.bytes }

    /** Folder name under filesDir; includes the revision so a future model never mixes files. */
    val folder = "whisper-tiny.en-int8-${REVISION.take(8)}"

    fun url(file: File) = "https://huggingface.co/$REPO/resolve/$REVISION/${file.name}"
}
