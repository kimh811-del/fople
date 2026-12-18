package com.dangeun.fople

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 곡마다 소리 크기(LUFS 비슷한 값)를 재서 저장하고, 기준 음량(-14 LUFS)에 맞게
 * 큰 곡은 볼륨을 줄이고 작은 곡은 LoudnessEnhancer로 안전하게 키워 준다.
 */
object Loudness {
    /** 기준 음량(-14 LUFS: 스트리밍 표준). */
    const val TARGET = -14.0
    private const val MAX_BOOST_MB = 800 // 최대 +8 dB 증폭 (LoudnessEnhancer 내부 리미터 적용)
    private const val MAX_SECONDS = 150
    private const val FAILED = -999.0
    private const val FILE = "loud.json"

    data class Adjustment(val volume: Float, val boostMb: Int) {
        companion object {
            val UNITY = Adjustment(1f, 0)
        }
    }

    private data class Entry(val l: Double, val m: Long)

    private val db = HashMap<String, Entry>()
    private var loaded = false

    @Synchronized
    private fun ensureLoaded(ctx: Context) {
        if (loaded) return
        loaded = true
        try {
            val f = File(ctx.filesDir, FILE)
            if (f.exists()) {
                val o = JSONObject(f.readText())
                for (k in o.keys()) {
                    val v = o.get(k)
                    if (v is JSONArray && v.length() >= 2) {
                        db[k] = Entry(v.getDouble(0), v.getLong(1))
                    } else if (v is Number) {
                        db[k] = Entry(v.toDouble(), 0L)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun save(ctx: Context) {
        try {
            val o = JSONObject()
            for ((k, e) in db) o.put(k, JSONArray().put(e.l).put(e.m))
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            val dst = File(ctx.filesDir, FILE)
            if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst) }
        } catch (_: Exception) {
        }
    }

    fun gainFromLoudness(l: Double): Double = min(1.0, 10.0.pow((TARGET - l) / 20.0))

    fun adjustmentFromLoudness(l: Double): Adjustment {
        val diffDb = TARGET - l
        return if (diffDb <= 0.0) {
            Adjustment(10.0.pow(diffDb / 20.0).toFloat().coerceIn(0.05f, 1f), 0)
        } else {
            Adjustment(1f, (diffDb * 100.0).toInt().coerceIn(0, MAX_BOOST_MB))
        }
    }

    /** 저장된 값이 있으면 보정값(볼륨+부스트), 없으면 null. 분석에 실패한 곡은 UNITY. */
    @Synchronized
    fun adjustmentFor(ctx: Context, id: String, modified: Long = 0L): Adjustment? {
        ensureLoaded(ctx)
        val e = db[id] ?: return null
        if (modified > 0L && e.m != modified) return null
        return if (e.l == FAILED) Adjustment.UNITY else adjustmentFromLoudness(e.l)
    }

    /** 저장된 값이 있으면 배율(0~1), 없으면 null. 분석에 실패한 곡은 1.0. */
    @Synchronized
    fun gainFor(ctx: Context, id: String, modified: Long = 0L): Double? {
        ensureLoaded(ctx)
        val e = db[id] ?: return null
        if (modified > 0L && e.m != modified) return null
        return if (e.l == FAILED) 1.0 else gainFromLoudness(e.l)
    }

    @Synchronized
    fun has(ctx: Context, id: String, modified: Long = 0L): Boolean {
        ensureLoaded(ctx)
        val e = db[id] ?: return false
        return modified <= 0L || e.m == modified
    }

    /** 곡 하나를 분석해 저장하고 보정값(볼륨+부스트)을 돌려준다. 실패하면 UNITY. */
    fun analyzeAdjustment(ctx: Context, id: String, uri: Uri, modified: Long = 0L): Adjustment {
        val l = try { measure(ctx, uri) } catch (_: Throwable) { null }
        synchronized(this) { db[id] = Entry(l ?: FAILED, modified) }
        return if (l == null) Adjustment.UNITY else adjustmentFromLoudness(l)
    }

    /** 곡 하나를 분석해 저장하고 배율을 돌려준다. 실패하면 1.0. */
    fun analyze(ctx: Context, id: String, uri: Uri, modified: Long = 0L): Double {
        val l = try { measure(ctx, uri) } catch (_: Throwable) { null }
        synchronized(this) { db[id] = Entry(l ?: FAILED, modified) }
        return if (l == null) 1.0 else gainFromLoudness(l)
    }

    // ---------- ITU-R BS.1770 방식 측정 ----------

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        var z1 = 0.0
        var z2 = 0.0
        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    private fun shelf(fs: Double): Biquad {
        val g = 4.0; val q = 1 / sqrt(2.0); val fc = 1500.0
        val k = tan(PI * fc / fs); val vh = 10.0.pow(g / 20); val vb = vh.pow(0.4996667741545416)
        val a0 = 1 + k / q + k * k
        return Biquad(
            (vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0,
            2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0
        )
    }

    private fun highPass(fs: Double): Biquad {
        val q = 0.5003270373253953; val fc = 38.13547087613982
        val k = tan(PI * fc / fs)
        val a0 = 1 + k / q + k * k
        return Biquad(1.0, -2.0, 1.0, 2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
    }

    private class Meter(val fs: Int, val ch: Int) {
        private val shelf = Array(ch) { shelf(fs.toDouble()) }
        private val hp = Array(ch) { highPass(fs.toDouble()) }
        private val block = fs * 4 / 10
        private val step = fs / 5
        private val ring = DoubleArray(block)
        private var pos = 0
        private var filled = 0
        private var since = 0
        val blocks = ArrayList<Double>()
        var frames = 0L

        /** 한 프레임 (앞의 두 채널만 사용). */
        fun frame(l: Double, r: Double) {
            var e = 0.0
            for (c in 0 until ch) {
                val x = if (c == 0) l else r
                val y = hp[c].process(shelf[c].process(x))
                e += y * y
            }
            ring[pos] = e
            pos = (pos + 1) % block
            frames++
            if (filled < block) filled++
            if (filled == block && ++since >= step) {
                since = 0
                var s = 0.0
                for (v in ring) s += v
                blocks.add(s / block)
            }
        }

        fun result(): Double? {
            if (blocks.isEmpty()) return null
            fun lk(z: Double) = -0.691 + 10 * log10(z)
            val above = blocks.filter { it > 0 && lk(it) > -70 }
            if (above.isEmpty()) return null
            val rel = lk(above.average()) - 10
            var gated = above.filter { lk(it) > rel }
            if (gated.isEmpty()) gated = above
            return lk(gated.average())
        }
    }

    private fun measure(ctx: Context, uri: Uri): Double? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { idx = i; fmt = f; break }
            }
            if (idx < 0 || fmt == null) return null
            ex.selectTrack(idx)
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()

            var fs = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var allCh = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (fs < 8000 || allCh < 1) return null
            var isFloat = false
            var meter = Meter(fs, min(2, allCh))
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var outDone = false
            var guard = 0

            while (!outDone) {
                if (!inDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = codec.getOutputBuffer(oi)
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset)
                        ob.limit(info.offset + info.size)
                        ob.order(ByteOrder.nativeOrder())
                        if (isFloat) {
                            val fb = ob.asFloatBuffer()
                            while (fb.remaining() >= allCh) {
                                val l = fb.get().toDouble()
                                val r = if (allCh > 1) fb.get().toDouble() else l
                                for (k in 2 until allCh) fb.get()
                                meter.frame(l, if (meter.ch > 1) r else l)
                            }
                        } else {
                            val sb = ob.asShortBuffer()
                            while (sb.remaining() >= allCh) {
                                val l = sb.get() / 32768.0
                                val r = if (allCh > 1) sb.get() / 32768.0 else l
                                for (k in 2 until allCh) sb.get()
                                meter.frame(l, if (meter.ch > 1) r else l)
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    if (meter.frames >= MAX_SECONDS.toLong() * fs) outDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    fs = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    allCh = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (fs < 8000 || allCh < 1) return null
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                    if (meter.frames == 0L) meter = Meter(fs, min(2, allCh))
                } else if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inDone && ++guard > 300) break   // 출력이 오지 않으면 포기
                }
            }
            return meter.result()
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { ex.release() } catch (_: Exception) {}
        }
    }
}
