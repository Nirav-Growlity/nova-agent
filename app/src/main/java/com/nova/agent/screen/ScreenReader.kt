package com.nova.agent.screen

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Reads the text in a screenshot, on the phone (the model is in the app; no picture leaves it).
 * Used before a coordinate tap: apps that draw their own screen (Flutter, games, web views) tell
 * accessibility nothing, and the policy must still see a "Pay" button.
 */
object ScreenReader {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun read(bitmap: Bitmap): Result<List<SeenText>> = suspendCancellableCoroutine { cont ->
        runCatching { recognizer.process(InputImage.fromBitmap(bitmap, 0)) }
            .onFailure { if (cont.isActive) cont.resume(Result.failure(it)) }
            .onSuccess { task ->
                task.addOnCompleteListener { done ->
                    if (!cont.isActive) return@addOnCompleteListener
                    val text = if (done.isSuccessful) done.result else null
                    if (text == null) {
                        cont.resume(Result.failure(done.exception ?: IllegalStateException("no result")))
                        return@addOnCompleteListener
                    }
                    cont.resume(Result.success(text.textBlocks.flatMapIndexed { i, block ->
                        block.lines.mapNotNull { line ->
                            line.boundingBox?.let { SeenText(line.text, Bounds(it.left, it.top, it.right, it.bottom), i) }
                        }
                    }))
                }
            }
    }
}
