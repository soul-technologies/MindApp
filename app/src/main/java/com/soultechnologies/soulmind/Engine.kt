package com.soultechnologies.soulmind

object Engine {
    init {
        System.loadLibrary("mind")
    }

    external fun nativeInit()
    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): String?
    external fun nativeReset(): Boolean
    external fun nativePrompt(text: String): Int
    external fun nativeCount(text: String): Int
    external fun nativeNext(temp: Float, topK: Int, topP: Float, penalty: Float): ByteArray?
    external fun nativeFree()
    external fun nativeInfo(): String
    external fun nativeEspeakInit(dataDir: String): Boolean
    external fun nativeIpa(text: String): String
    /** The ONNX Runtime the APK actually ships, as the library reports it. */
    external fun nativeVocaVersion(): String
    /** Loads the tiny-voca model on the shared runtime; null on success, else the reason. */
    external fun nativeVocaLoad(path: String): String?
    external fun nativeVocaRun(tokens: LongArray, stress: LongArray, voice: Long, speed: Float): FloatArray?
    external fun nativeVocaError(): String
    external fun nativeVocaClose()
    external fun nativeSampler(
        temp: Float, topK: Int, topP: Float, minP: Float,
        penaltyLastN: Int, repeat: Float, freq: Float, present: Float,
        dryMult: Float, dryBase: Float, dryAllowed: Int, dryLastN: Int
    )
}
