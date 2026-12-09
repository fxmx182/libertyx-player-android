package com.mauricio.libertyx.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * O foco de áudio do player de vídeo: um som de cada vez.
 *
 * O Android não impede dois apps de tocarem juntos — quem toca pede a vez, e
 * quem perde a vez se cala. Sem pedir, o filme tocava por cima da música de
 * outro app, e a música de outro app tocava por cima do filme. O Google recusou
 * a versão de produção exatamente por isso ("plays two audio tracks at the same
 * time", 08/12/2026).
 *
 * O serviço do carro e da tela apagada (`LibertyXMediaService`) tem o seu
 * próprio pedido. Como os dois são pedidos separados, um também cala o outro:
 * começar algo no carro pausa o filme na tela, e vice-versa.
 */
class FocoDeAudio(context: Context, private val aoMudar: (Int) -> Unit) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val ouvinte = AudioManager.OnAudioFocusChangeListener { aoMudar(it) }
    private var pedido: AudioFocusRequest? = null

    /** Temos a vez agora. */
    var temFoco = false
        private set

    /** Pede a vez; `false` quando o sistema nega (numa ligação, por exemplo). */
    fun pedir(): Boolean {
        // Pedir de novo faria o sistema avisar o pedido anterior — o nosso —
        // que ele perdeu a vez, e o filme pausaria logo depois de começar.
        if (temFoco) return true
        val resultado = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val novo = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener(ouvinte)
                .build()
            pedido = novo
            audio.requestAudioFocus(novo)
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(ouvinte, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        temFoco = resultado == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return temFoco
    }

    /** Devolve a vez: quem foi calado por nós pode voltar. */
    fun largar() {
        if (!temFoco) return
        temFoco = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            pedido?.let { audio.abandonAudioFocusRequest(it) }
            pedido = null
        } else {
            @Suppress("DEPRECATION")
            audio.abandonAudioFocus(ouvinte)
        }
    }
}
