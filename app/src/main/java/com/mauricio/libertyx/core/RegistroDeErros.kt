package com.mauricio.libertyx.core

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import com.mauricio.libertyx.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * O registro que a pessoa copia nos Ajustes e cola na conversa de suporte —
 * o mesmo do iPhone.
 *
 * Num aparelho dos outros não há depurador nem logcat à mão, e o relatório de
 * travamento da Play só chega agregado. Aqui fica, num arquivo do próprio app:
 *
 * - o que o player fez: abrir, buscar, mudar a velocidade, os estados;
 * - os problemas: leitura que caiu, servidor que não respondeu;
 * - a exceção que derrubou o app, com a pilha de chamadas;
 * - por que a sessão anterior terminou, como o Android conta (travamento
 *   nativo, tela travada, falta de memória — do Android 11 em diante).
 *
 * Os avisos e erros do próprio VLC (ele escreve no logcat com `-v`) entram na
 * hora de ler: o logcat do próprio processo o app pode ler sem permissão.
 *
 * Só o fim do arquivo é guardado: o que interessa é o que veio logo antes do
 * problema. Senhas e tokens nunca passam por aqui.
 */
object RegistroDeErros {

    private const val TETO = 512 * 1024
    private const val CHAVE_SAIDA = "registro.ultimaSaidaVista"

    private val fila = Executors.newSingleThreadExecutor { Thread(it, "libertyx-registro").apply { isDaemon = true } }
    private val formato = SimpleDateFormat("dd/MM HH:mm:ss.SSS", Locale.ROOT)
    @Volatile private var arquivo: File? = null

    /** Na abertura do app, antes de qualquer tela. */
    fun iniciar(contexto: Context) {
        val app = contexto.applicationContext
        arquivo = File(app.filesDir, "registro-de-erros.txt")
        fila.execute {
            aparar()
            gravar(
                linha(
                    "── App aberto · LibertyX Player ${BuildConfig.VERSION_NAME} · ${BuildConfig.COMMIT} · " +
                        "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}"
                )
            )
            runCatching { saidasAnteriores(app) }
        }

        val anterior = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, erro ->
            // Grava antes de o processo cair: a fila não teria tempo.
            runCatching { gravar(linha("💥 Exceção na thread ${thread.name}: ${erro.stackTraceToString()}")) }
            anterior?.uncaughtException(thread, erro)
        }
    }

    /** Uma linha, com a hora na frente. Não espera a gravação. */
    fun anotar(texto: String) {
        val agora = Date()
        fila.execute { gravar("${formato.format(agora)} $texto\n") }
    }

    /** Algo deu errado — a mesma linha, com a marca de problema. */
    fun problema(texto: String) = anotar("erro: $texto")

    /** O registro inteiro, do mais antigo ao mais novo. */
    fun texto(): String = fila.submit<String> { arquivo?.takeIf { it.exists() }?.readText().orEmpty() }.get()

    /**
     * Os avisos e erros do VLC (e das outras partes do app) que ainda estão
     * no logcat desta sessão. Some quando o app fecha — por isso é lido na
     * hora de mostrar e de copiar.
     */
    fun doLogcat(): String = runCatching {
        val processo = ProcessBuilder(
            "logcat", "-d", "-v", "time", "--pid=${Process.myPid()}", "*:W",
        ).redirectErrorStream(true).start()
        val linhas = processo.inputStream.bufferedReader().readLines()
        processo.waitFor()
        linhas.filterNot { linha -> linha.startsWith("--------- beginning of") || RUIDO.any { it in linha } }
            .takeLast(400).joinToString("\n")
    }.getOrDefault("")

    /**
     * O que o sistema grita sem querer dizer nada: o OpenGL do emulador e de
     * alguns aparelhos a cada quadro, o gesto de voltar. Escondia o que importa.
     */
    private val RUIDO = listOf(
        "s_glBindAttribLocation", "EGL_emulation", "OpenGLRenderer", "WindowOnBackDispatcher",
        "HWUI", "eglMakeCurrent", "gralloc",
    )

    fun limpar() {
        fila.submit { arquivo?.writeText("") }.get()
        anotar("── Registro limpo · LibertyX Player ${BuildConfig.VERSION_NAME} · ${BuildConfig.COMMIT}")
    }

    // MARK: - Por dentro

    private fun linha(texto: String) = "${formato.format(Date())} $texto\n"

    @Synchronized
    private fun gravar(linha: String) {
        val alvo = arquivo ?: return
        runCatching { alvo.appendText(linha) }
    }

    /** Mantém só a metade mais nova quando o arquivo passa do teto. */
    private fun aparar() {
        val alvo = arquivo ?: return
        if (!alvo.exists() || alvo.length() <= TETO) return
        val dados = alvo.readBytes()
        var inicio = dados.size - TETO / 2
        // Começa numa linha inteira.
        while (inicio < dados.size && dados[inicio] != '\n'.code.toByte()) inicio++
        alvo.writeBytes(dados.copyOfRange(minOf(inicio + 1, dados.size), dados.size))
    }

    /**
     * Por que as sessões anteriores terminaram, do jeito que o Android conta
     * (Android 11+). Uma saída normal — a pessoa fechou, o sistema recolheu o
     * app parado em segundo plano — não interessa; só as que derrubaram o app.
     */
    private fun saidasAnteriores(contexto: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val am = contexto.getSystemService(ActivityManager::class.java) ?: return
        val prefs = Prefs.get(contexto)
        val vista = prefs.getLong(CHAVE_SAIDA, 0L)
        val saidas = am.getHistoricalProcessExitReasons(contexto.packageName, 0, 8)
            .filter { it.timestamp > vista }
            .sortedBy { it.timestamp }
        if (saidas.isEmpty()) return
        prefs.edit().putLong(CHAVE_SAIDA, saidas.maxOf { it.timestamp }).apply()
        for (saida in saidas) {
            val motivo = when (saida.reason) {
                ApplicationExitInfo.REASON_CRASH -> "💥 fechou por exceção"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "💥 fechou por travamento nativo (VLC ou outra biblioteca)"
                ApplicationExitInfo.REASON_ANR -> "🧊 a tela travou e o Android fechou o app"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "⚠️ fechado por falta de memória"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "⚠️ fechado por usar recursos demais"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "💥 não conseguiu iniciar"
                else -> continue
            }
            val quando = formato.format(Date(saida.timestamp))
            val descricao = saida.description?.let { " — $it" }.orEmpty()
            gravar(linha("A sessão anterior terminou em $quando: $motivo$descricao"))
            // A pilha das threads no momento da trava: o começo basta.
            if (saida.reason == ApplicationExitInfo.REASON_ANR) {
                runCatching {
                    saida.traceInputStream?.bufferedReader()?.use { leitor ->
                        val pilha = leitor.lineSequence().take(80).joinToString("\n")
                        if (pilha.isNotBlank()) gravar("$pilha\n")
                    }
                }
            }
        }
    }
}
