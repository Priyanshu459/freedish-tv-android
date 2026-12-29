package com.freedishtv.android.player

import android.media.MediaCodecList
import com.freedishtv.android.domain.model.CodecSupport
import java.util.Locale

class AndroidCodecSupport : CodecSupport {

    private val supportedDecoderMimes: Set<String> by lazy {
        val mimes = HashSet<String>()
        val list = MediaCodecList(MediaCodecList.ALL_CODECS)
        for (info in list.codecInfos) {
            if (info.isEncoder) continue
            for (type in info.supportedTypes) {
                mimes.add(type.lowercase(Locale.US))
            }
        }
        mimes
    }

    override fun isHevcSupported(): Boolean {
        return "video/hevc" in supportedDecoderMimes
    }

    override fun isVideoCodecSupported(codec: String): Boolean {
        val normalized = codec.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return true
        val mime = when {
            normalized.startsWith("hvc1") || normalized.startsWith("hev1") || normalized.contains("hevc") || normalized.contains("h265") ->
                "video/hevc"
            normalized.startsWith("avc1") || normalized.startsWith("avc3") || normalized.contains("h264") ->
                "video/avc"
            normalized.startsWith("vp09") || normalized.startsWith("vp9") ->
                "video/x-vnd.on2.vp9"
            normalized.startsWith("vp08") || normalized.startsWith("vp8") ->
                "video/x-vnd.on2.vp8"
            normalized.startsWith("av01") || normalized.contains("av1") ->
                "video/av01"
            else -> return true
        }
        return mime in supportedDecoderMimes
    }

    override fun isAudioCodecSupported(codec: String): Boolean {
        val normalized = codec.trim().lowercase(Locale.US)
        if (normalized.isEmpty()) return true
        val mime = when {
            normalized.startsWith("mp4a") || normalized.contains("aac") ->
                "audio/mp4a-latm"
            normalized.startsWith("ac-3") || normalized == "ac3" ->
                "audio/ac3"
            normalized.startsWith("ec-3") || normalized == "eac3" ->
                "audio/eac3"
            normalized.startsWith("opus") ->
                "audio/opus"
            normalized.startsWith("vorbis") ->
                "audio/vorbis"
            normalized.startsWith("mp3") || normalized.startsWith("mp4a.40.34") ->
                "audio/mpeg"
            normalized.startsWith("flac") ->
                "audio/flac"
            else -> return true
        }
        return mime in supportedDecoderMimes
    }
}
