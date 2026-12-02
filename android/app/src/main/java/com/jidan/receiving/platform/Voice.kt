package com.jidan.receiving.platform

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * 语音播报（FB-11）：用系统 TTS 说一句中文。没有中文语音、引擎连不上时不报错，只是不说。
 * 建出来就去连 TTS 引擎（要一会儿），连上之前要说的话等连上再按顺序说；页面销毁时 [release]。
 * 每句在 logcat 打一行（tag `Voice`）：播、播完，或者为什么不播。
 */
class Voice(context: Context) {
    private enum class State { CONNECTING, READY, MUTE }

    private var state = State.CONNECTING
    private val pending = mutableListOf<String>()

    private val tts: TextToSpeech? = try {
        TextToSpeech(context.applicationContext) { status -> onInit(status) }
    } catch (e: Throwable) {
        Log.w(TAG, "连不上 TTS 引擎，不播", e)
        null
    }

    init {
        if (tts == null) state = State.MUTE
    }

    fun say(text: String) {
        when (state) {
            State.CONNECTING -> pending += text
            State.MUTE -> Log.i(TAG, "不播（没有中文语音）：$text")
            State.READY -> try {
                Log.i(TAG, "播：$text")
                tts?.speak(text, TextToSpeech.QUEUE_ADD, null, text)
            } catch (e: Throwable) {
                Log.w(TAG, "播放出错：$text", e)
            }
        }
    }

    fun release() {
        pending.clear()
        state = State.MUTE
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Throwable) {
        }
    }

    private fun onInit(status: Int) {
        if (state == State.MUTE) return // 还没连上页面就关了
        val t = tts
        val chinese = try {
            t != null && status == TextToSpeech.SUCCESS && t.setLanguage(Locale.SIMPLIFIED_CHINESE) >= TextToSpeech.LANG_AVAILABLE
        } catch (_: Throwable) {
            false
        }
        Log.i(TAG, "TTS 引擎 ${t?.defaultEngine ?: "无"}，中文${if (chinese) "可用" else "不可用"}")
        state = if (chinese) State.READY else State.MUTE
        t?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) {
                Log.i(TAG, "播完：$utteranceId")
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                Log.w(TAG, "播放出错：$utteranceId")
            }
        })
        val waiting = pending.toList()
        pending.clear()
        waiting.forEach(::say)
    }

    private companion object {
        const val TAG = "Voice"
    }
}
