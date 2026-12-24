package com.dangeun.fople

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.File

/** 홈 화면 위젯: 커버 + 곡 제목 + 셔플/이전/재생/다음/반복. */
class PlayerWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return
        if (action in ACTIONS) {
            sendCommand(context.applicationContext, action, goAsync())
        }
    }

    private fun sendCommand(app: Context, action: String, pending: PendingResult) {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val future = MediaController.Builder(app, token).buildAsync()
        future.addListener({
            val c = runCatching { future.get() }.getOrNull()
            if (c == null) {
                pending.finish()
                return@addListener
            }
            when (action) {
                ACTION_TOGGLE -> when {
                    c.isPlaying -> c.pause()
                    c.mediaItemCount == 0 -> {
                        val tracks = PlayerStore.loadTracks(app)
                        if (tracks.isNotEmpty()) {
                            val idx = if (c.shuffleModeEnabled) (0 until tracks.size).random() else 0
                            c.setMediaItems(tracks.map { it.toMediaItem() }, idx, C.TIME_UNSET)
                            c.prepare()
                            c.play()
                        }
                    }
                    else -> {
                        if (c.playbackState == Player.STATE_IDLE) c.prepare()
                        c.play()
                    }
                }
                ACTION_NEXT -> c.seekToNext()
                ACTION_PREV -> c.seekToPrevious()
                ACTION_SHUFFLE -> c.shuffleModeEnabled = !c.shuffleModeEnabled
                ACTION_REPEAT -> c.repeatMode = when (c.repeatMode) {
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
            }
            // 명령이 전달될 시간을 준 뒤 연결을 정리한다
            Handler(Looper.getMainLooper()).postDelayed({
                c.release()
                pending.finish()
            }, 1500)
        }, ContextCompat.getMainExecutor(app))
    }

    companion object {
        const val ACTION_TOGGLE = "com.dangeun.fople.widget.TOGGLE"
        const val ACTION_NEXT = "com.dangeun.fople.widget.NEXT"
        const val ACTION_PREV = "com.dangeun.fople.widget.PREV"
        const val ACTION_SHUFFLE = "com.dangeun.fople.widget.SHUFFLE"
        const val ACTION_REPEAT = "com.dangeun.fople.widget.REPEAT"
        private val ACTIONS = setOf(ACTION_TOGGLE, ACTION_NEXT, ACTION_PREV, ACTION_SHUFFLE, ACTION_REPEAT)

        private const val ART_FILE = "widget_art.png"
        private const val ART_SIZE = 200
        private const val COLOR_ON = 0xFF7CF29A.toInt()
        private const val COLOR_OFF = 0x80FFFFFF.toInt()
        private const val COLOR_MAIN = 0xFFFFFFFF.toInt()

        /** 재생 상태를 저장하고 위젯을 다시 그린다. */
        fun push(context: Context, title: String, playing: Boolean, shuffle: Boolean, repeat: Int) {
            PlayerStore.saveWidget(context, title, playing, shuffle, repeat)
            render(context)
        }

        /** 위젯용 원형 커버를 저장한다. null이면 기본 그림으로 돌아간다. */
        fun saveArt(context: Context, cover: Bitmap?) {
            val file = File(context.filesDir, ART_FILE)
            if (cover == null) {
                file.delete()
                return
            }
            try {
                val out = Bitmap.createBitmap(ART_SIZE, ART_SIZE, Bitmap.Config.ARGB_8888)
                val scale = ART_SIZE.toFloat() / minOf(cover.width, cover.height)
                val matrix = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(
                        (ART_SIZE - cover.width * scale) / 2f,
                        (ART_SIZE - cover.height * scale) / 2f
                    )
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    shader = BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        .also { it.setLocalMatrix(matrix) }
                }
                Canvas(out).drawCircle(ART_SIZE / 2f, ART_SIZE / 2f, ART_SIZE / 2f, paint)
                file.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } catch (_: Throwable) {
                file.delete()
            }
        }

        private fun render(context: Context) {
            val w = PlayerStore.loadWidget(context)
            val views = RemoteViews(context.packageName, R.layout.widget_player)

            views.setTextViewText(R.id.widget_title, w.title.ifEmpty { "FOPLE" })

            val artFile = File(context.filesDir, ART_FILE)
            val art = if (artFile.exists()) BitmapFactory.decodeFile(artFile.path) else null
            if (art != null) views.setImageViewBitmap(R.id.widget_art, art)
            else views.setImageViewResource(R.id.widget_art, R.drawable.widget_art_placeholder)

            views.setImageViewResource(
                R.id.widget_play,
                if (w.playing) R.drawable.ic_pause else R.drawable.ic_play
            )
            views.setImageViewResource(
                R.id.widget_repeat,
                if (w.repeat == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat
            )
            views.setInt(R.id.widget_shuffle, "setColorFilter", if (w.shuffle) COLOR_ON else COLOR_OFF)
            views.setInt(
                R.id.widget_repeat, "setColorFilter",
                if (w.repeat != Player.REPEAT_MODE_OFF) COLOR_ON else COLOR_OFF
            )
            views.setInt(R.id.widget_prev, "setColorFilter", COLOR_MAIN)
            views.setInt(R.id.widget_play, "setColorFilter", COLOR_MAIN)
            views.setInt(R.id.widget_next, "setColorFilter", COLOR_MAIN)

            views.setOnClickPendingIntent(R.id.widget_shuffle, broadcast(context, ACTION_SHUFFLE, 4))
            views.setOnClickPendingIntent(R.id.widget_prev, broadcast(context, ACTION_PREV, 1))
            views.setOnClickPendingIntent(R.id.widget_play, broadcast(context, ACTION_TOGGLE, 2))
            views.setOnClickPendingIntent(R.id.widget_next, broadcast(context, ACTION_NEXT, 3))
            views.setOnClickPendingIntent(R.id.widget_repeat, broadcast(context, ACTION_REPEAT, 5))

            val openApp = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            views.setOnClickPendingIntent(R.id.widget_title, openApp)
            views.setOnClickPendingIntent(R.id.widget_art, openApp)

            try {
                AppWidgetManager.getInstance(context)
                    .updateAppWidget(ComponentName(context, PlayerWidget::class.java), views)
            } catch (_: Exception) {
            }
        }

        private fun broadcast(context: Context, action: String, code: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context, code,
                Intent(context, PlayerWidget::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
    }
}
