package com.mauricio.libertyx.rede

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.mauricio.libertyx.R
import com.mauricio.libertyx.core.Prefs
import com.mauricio.libertyx.core.RegistroDeErros
import com.mauricio.libertyx.core.Textos
import com.mauricio.libertyx.smb.SmbBrowser
import com.mauricio.libertyx.smb.SmbMetadados
import com.mauricio.libertyx.smb.SmbServer
import com.mauricio.libertyx.smb.SmbServerStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.log10

// MARK: - O que se mede

/**
 * Um servidor da lista do teste de velocidade: os SMB e as contas HTTP
 * (WebDAV, Jellyfin, Emby) numa lista só.
 */
class AlvoDeTeste private constructor(val smb: SmbServer?, val conta: ContaDeRede?) {
    val id: String get() = smb?.id ?: conta!!.id
    val nome: String get() = smb?.name ?: conta!!.nome
    val tipo: String get() = if (smb != null) "SMB" else conta!!.tipo.nome
    val endereco: String get() = smb?.displayHost ?: conta!!.enderecoCurto

    /** Onde bater para medir a resposta: o mesmo servidor e a mesma porta que o player usa. */
    val hostEPorta: Pair<String, Int>?
        get() {
            smb?.let { return it.host to it.port }
            val uri = android.net.Uri.parse(conta!!.endereco)
            val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
            return host to (uri.port.takeIf { it > 0 } ?: if (uri.scheme == "https") 443 else 80)
        }

    companion object {
        fun todos(contexto: Context): List<AlvoDeTeste> =
            SmbServerStore.get(contexto).servers.map { AlvoDeTeste(it, null) } +
                ContasDeRede.get(contexto).contas.filter { it.tipo != ContaDeRede.Tipo.IPTV }.map { AlvoDeTeste(null, it) }
    }
}

// MARK: - Resultado

data class ResultadoDeVelocidade(
    /** A banda sustentada, em megabits por segundo — a unidade da operadora e do roteador. */
    val mbps: Double,
    val pico: Double,
    /** Ida e volta até o servidor, em milissegundos. */
    val resposta: Double?,
    /** Quanto a resposta varia de uma vez para outra: Wi-Fi disputado ou sinal fraco. */
    val variacao: Double?,
    val ip: String?,
    val interfaceDeRede: String?,
    val megabytes: Double,
    val segundos: Double,
    val quando: Long,
    /** A banda a cada instante, para o desenho da onda. */
    val amostras: List<Double>,
    /** O que foi lido: o nome do arquivo ou o teste do próprio servidor. */
    val lido: String?,
    /** Quantas vezes a leitura caiu e foi refeita durante o teste. */
    val tropecos: Int,
) {
    /** Endereço da rede de casa (ou de VPN) e não da internet. */
    val naRedeDeCasa: Boolean? get() = ip?.let(::ehLocal)

    fun json() = JSONObject().apply {
        put("mbps", mbps); put("pico", pico)
        resposta?.let { put("resposta", it) }; variacao?.let { put("variacao", it) }
        ip?.let { put("ip", it) }; interfaceDeRede?.let { put("interface", it) }
        put("megabytes", megabytes); put("segundos", segundos); put("quando", quando)
        put("amostras", JSONArray(amostras)); lido?.let { put("lido", it) }; put("tropecos", tropecos)
    }

    companion object {
        fun de(o: JSONObject) = ResultadoDeVelocidade(
            mbps = o.optDouble("mbps"), pico = o.optDouble("pico"),
            resposta = o.optDouble("resposta").takeUnless { it.isNaN() },
            variacao = o.optDouble("variacao").takeUnless { it.isNaN() },
            ip = o.optString("ip").ifEmpty { null }, interfaceDeRede = o.optString("interface").ifEmpty { null },
            megabytes = o.optDouble("megabytes"), segundos = o.optDouble("segundos"), quando = o.optLong("quando"),
            amostras = o.optJSONArray("amostras")?.let { a -> (0 until a.length()).map { a.optDouble(it) } }.orEmpty(),
            lido = o.optString("lido").ifEmpty { null }, tropecos = o.optInt("tropecos"),
        )

        fun ehLocal(ip: String): Boolean {
            val p = ip.split('.').mapNotNull { it.toIntOrNull() }
            if (p.size == 4) {
                return when {
                    p[0] == 10 || p[0] == 127 -> true
                    p[0] == 192 && p[1] == 168 -> true
                    p[0] == 169 && p[1] == 254 -> true
                    p[0] == 172 && p[1] in 16..31 -> true
                    // Tailscale e afins: endereço de operadora, mas é a sua rede.
                    p[0] == 100 && p[1] in 64..127 -> true
                    else -> false
                }
            }
            val v6 = ip.lowercase(Locale.ROOT)
            return v6 == "::1" || v6.startsWith("fe80") || v6.startsWith("fd") || v6.startsWith("fc")
        }
    }
}

/**
 * O que dá para tocar com cada banda, com folga para os picos — um filme de
 * 40 Mb/s em média passa de 80 nas cenas de ação.
 */
enum class DegrauDeQualidade(val minimo: Double) {
    SD(4.0), HD(8.0), FULL_HD(20.0), UHD(60.0), REMUX(130.0);

    val nome: String
        get() = when (this) {
            SD -> "SD"
            HD -> "720p"
            FULL_HD -> "1080p"
            UHD -> "4K"
            REMUX -> Textos.get(R.string.vel_remux)
        }
}

enum class NotaDeVelocidade(val nomeRes: Int, val vereditoRes: Int) {
    VOANDO(R.string.vel_voando, R.string.vel_veredito_qualquer),
    EXCELENTE(R.string.vel_excelente, R.string.vel_veredito_qualquer),
    MUITO_BOA(R.string.vel_muito_boa, R.string.vel_veredito_4k),
    BOA(R.string.vel_boa, R.string.vel_veredito_1080),
    RAZOAVEL(R.string.vel_razoavel, R.string.vel_veredito_720),
    FRACA(R.string.vel_fraca, R.string.vel_veredito_lenta);

    companion object {
        fun de(mbps: Double) = when {
            mbps >= 300 -> VOANDO
            mbps >= 130 -> EXCELENTE
            mbps >= 60 -> MUITO_BOA
            mbps >= 20 -> BOA
            mbps >= 8 -> RAZOAVEL
            else -> FRACA
        }
    }
}

// MARK: - Teste

/**
 * Mede cada servidor como o player o usa — o mesmo teste do iPhone: primeiro a
 * resposta (quanto demora a ida e volta), depois a banda, lendo um arquivo de
 * verdade por alguns segundos, sem gravar nada no servidor.
 *
 * O estado é de Compose: a tela o lê direto, e só a thread da tela o muda.
 */
object TesteDeVelocidade {

    enum class Fase { PARADO, RESPOSTA, PREPARANDO, BAIXANDO, PRONTO, FALHOU }

    val emTeste = mutableStateOf<String?>(null)
    val fase = mutableStateOf(Fase.PARADO)
    /** A banda neste instante, em Mb/s. */
    val agora = mutableDoubleStateOf(0.0)
    val amostras = mutableStateListOf<Double>()
    /** De 0 a 1, a parte da leitura já feita. */
    val progresso = mutableFloatStateOf(0f)
    val lendo = mutableStateOf<String?>(null)
    val resposta = mutableStateOf<Double?>(null)
    val resultados = mutableStateMapOf<String, ResultadoDeVelocidade>()
    val falhas = mutableStateMapOf<String, String>()
    /** Os que ainda vão ser medidos no "Testar todos". */
    val fila = mutableStateListOf<String>()
    /** O último medido, que o velocímetro mostra quando nada está rodando. */
    val ultimo = mutableStateOf<String?>(null)

    /**
     * Quanto dura a leitura. Curto demais e o Wi-Fi não chega a acelerar;
     * longo demais e ninguém espera o "Testar todos" acabar.
     */
    private const val DURACAO = 8.0
    private const val CHAVE = "libertyx.velocidades"

    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tarefa: Job? = null
    private var carregado = false

    val rodando: Boolean get() = emTeste.value != null || fila.isNotEmpty()

    /** Os resultados guardados, uma vez por processo. */
    fun carregar(contexto: Context) {
        if (carregado) return
        carregado = true
        runCatching {
            val o = JSONObject(Prefs.get(contexto).getString(CHAVE, "{}") ?: "{}")
            o.keys().forEach { chave -> resultados[chave] = ResultadoDeVelocidade.de(o.getJSONObject(chave)) }
        }
        ultimo.value = resultados.maxByOrNull { it.value.quando }?.key
    }

    fun testar(contexto: Context, alvos: List<AlvoDeTeste>) {
        cancelar()
        if (alvos.isEmpty()) return
        val app = contexto.applicationContext
        fila.addAll(alvos.map { it.id })
        tarefa = escopo.launch {
            for (alvo in alvos) {
                fila.remove(alvo.id)
                medir(app, alvo)
            }
            emTeste.value = null
            fila.clear()
        }
    }

    fun cancelar() {
        tarefa?.cancel()
        tarefa = null
        fila.clear()
        if (emTeste.value != null) {
            emTeste.value = null
            fase.value = Fase.PARADO
            agora.doubleValue = 0.0
        }
    }

    private suspend fun medir(contexto: Context, alvo: AlvoDeTeste) {
        emTeste.value = alvo.id
        ultimo.value = alvo.id
        falhas.remove(alvo.id)
        agora.doubleValue = 0.0
        amostras.clear()
        progresso.floatValue = 0f
        lendo.value = null
        resposta.value = null
        fase.value = Fase.RESPOSTA

        val (host, porta) = alvo.hostEPorta ?: return falhar(alvo, Textos.get(R.string.erro_endereco_invalido))
        val medida = Resposta.medir(contexto, host, porta)
            ?: return falhar(alvo, Textos.get(R.string.vel_sem_resposta))
        resposta.value = medida.mediana

        fase.value = Fase.PREPARANDO
        val contador = Contador()
        val leitura = escopo.launch(Dispatchers.IO) {
            try {
                Fonte.ler(contexto, alvo, contador)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                contador.erro = e
            } finally {
                contador.terminou = true
            }
        }

        val comeco = relogio()
        var inicio: Pair<Double, Long>? = null
        var marco: Pair<Double, Long>? = null
        var depoisDoMarco = 0
        val chegadas = ArrayDeque<Pair<Double, Long>>()
        var ultima = comeco to 0L

        try {
            while (true) {
                delay(200)
                val t = relogio()
                val chegada = contador.chegada
                if (lendo.value == null) contador.arquivo?.let { lendo.value = it }

                val primeira = inicio
                if (primeira == null) {
                    if (chegada.second > 0) {
                        inicio = chegada
                        ultima = chegada
                        chegadas.clear(); chegadas.addLast(chegada)
                        fase.value = Fase.BAIXANDO
                    } else if (contador.terminou || t - comeco > 30) {
                        break
                    }
                    continue
                }

                if (chegada.second > ultima.second) {
                    ultima = chegada
                    chegadas.addLast(chegada)
                    // O primeiro segundo fica de fora da média: é a conexão
                    // acelerando, não a banda do servidor.
                    if (marco == null && chegada.first - primeira.first >= 1) marco = chegada
                    else if (marco != null) depoisDoMarco++
                }
                // Contado entre chegadas, e não pela hora da amostra: o SMB
                // entrega em blocos, e medir pelo relógio fazia o número pular
                // entre zero e o dobro.
                val referencia = partida(marco, depoisDoMarco, contador.inicioDaLeitura ?: (primeira.first - 0.2))
                if (ultima.first > referencia.first) {
                    agora.doubleValue = (ultima.second - referencia.second) * 8 / 1_000_000.0 / (ultima.first - referencia.first)
                }
                // A onda: a banda em janelas de um segundo e meio.
                while (chegadas.size > 2 && ultima.first - chegadas.first().first > 1.5) chegadas.removeFirst()
                val velha = chegadas.firstOrNull()
                if (velha != null && ultima.first > velha.first) {
                    amostras.add((ultima.second - velha.second) * 8 / 1_000_000.0 / (ultima.first - velha.first))
                }
                progresso.floatValue = ((t - primeira.first) / DURACAO).coerceAtMost(1.0).toFloat()
                if (t - primeira.first >= DURACAO || contador.terminou) break
            }
        } finally {
            contador.parar = true
            leitura.cancel()
        }

        val partidaFinal = partida(marco, depoisDoMarco, contador.inicioDaLeitura ?: ((inicio?.first ?: comeco) - 0.2))
        val primeira = inicio
        // Chegou alguma coisa e depois nada: o servidor parou no meio. Mostrar
        // "0 Mb/s" como se fosse a banda enganaria.
        if (primeira == null || ultima.second <= partidaFinal.second || ultima.first <= partidaFinal.first) {
            val erro = contador.erro
            val motivo = when {
                erro is ErroDeServidor || erro is ErroDoTeste -> erro.message.orEmpty()
                erro != null -> Textos.get(R.string.vel_leitura_falhou, erro.message ?: erro.javaClass.simpleName)
                primeira == null && contador.arquivo != null -> Textos.get(R.string.vel_lenta_demais)
                primeira == null -> Textos.get(R.string.vel_nada_a_tempo)
                else -> Textos.get(R.string.vel_parou_no_meio)
            }
            return falhar(alvo, motivo)
        }

        val mbps = (ultima.second - partidaFinal.second) * 8 / 1_000_000.0 / (ultima.first - partidaFinal.first)
        val resultado = ResultadoDeVelocidade(
            mbps = mbps,
            pico = maxOf(mbps, amostras.maxOrNull() ?: 0.0),
            resposta = medida.mediana,
            variacao = medida.variacao,
            ip = medida.ip,
            interfaceDeRede = medida.interfaceDeRede,
            megabytes = ultima.second / 1_000_000.0,
            segundos = ultima.first - primeira.first,
            quando = System.currentTimeMillis(),
            amostras = resumir(amostras.toList(), 48),
            lido = contador.arquivo,
            tropecos = contador.tropecos,
        )
        resultados[alvo.id] = resultado
        agora.doubleValue = mbps
        progresso.floatValue = 1f
        fase.value = Fase.PRONTO
        emTeste.value = null
        guardar(contexto)
        RegistroDeErros.anotar(
            "velocidade: ${alvo.tipo} ${alvo.endereco} → ${mbps.toInt()} Mb/s, resposta " +
                "%.1f ms, %.0f MB".format(Locale.ROOT, medida.mediana, resultado.megabytes)
        )
    }

    private fun falhar(alvo: AlvoDeTeste, motivo: String) {
        falhas[alvo.id] = motivo
        fase.value = Fase.FALHOU
        agora.doubleValue = 0.0
        emTeste.value = null
        RegistroDeErros.anotar("velocidade: ${alvo.tipo} ${alvo.endereco} falhou: $motivo")
    }

    private fun guardar(contexto: Context) {
        val o = JSONObject()
        resultados.forEach { (chave, valor) -> o.put(chave, valor.json()) }
        Prefs.get(contexto).edit().putString(CHAVE, o.toString()).apply()
    }

    internal fun relogio(): Double = SystemClock.elapsedRealtimeNanos() / 1e9

    /**
     * De onde contar a banda. Com muitos pedaços chegando, conta-se a partir
     * de um segundo depois do primeiro: o começo é a conexão acelerando. Com
     * poucos (numa rede lenta chegam cinco ou seis blocos em todo o teste),
     * conta-se desde o pedido: deixar o primeiro de fora inflava o número.
     */
    private fun partida(marco: Pair<Double, Long>?, depoisDoMarco: Int, inicio: Double): Pair<Double, Long> =
        if (marco != null && depoisDoMarco >= 8) marco else inicio to 0L

    /** A onda guardada com poucos pontos: é só para o desenho. */
    private fun resumir(valores: List<Double>, pontos: Int): List<Double> {
        if (valores.size <= pontos) return valores
        val passo = valores.size.toDouble() / pontos
        return (0 until pontos).map { i ->
            val de = (i * passo).toInt()
            val ate = maxOf(de + 1, ((i + 1) * passo).toInt()).coerceAtMost(valores.size)
            valores.subList(de, ate).average()
        }
    }

    /** Fração de 0 a 1 na escala logarítmica do velocímetro, de 1 a 1000 Mb/s. */
    fun fracao(mbps: Double): Float = (log10(maxOf(mbps, 1.0)) / 3).coerceIn(0.0, 1.0).toFloat()
}

// MARK: - Resposta

/**
 * A ida e volta até o servidor, medida abrindo a conexão TCP na porta que o
 * player usa. É o mesmo aperto de mão de toda abertura de vídeo e de toda
 * busca — e não depende de o servidor ter um "ping".
 */
private object Resposta {

    class Medida(val mediana: Double, val variacao: Double, val ip: String?, val interfaceDeRede: String?)

    suspend fun medir(contexto: Context, host: String, porta: Int, vezes: Int = 7): Medida? =
        withContext(Dispatchers.IO) {
            val tempos = mutableListOf<Double>()
            var ip: String? = null
            repeat(vezes) {
                coroutineContext.ensureActive()
                val uma = runInterruptible { umaConexao(host, porta) } ?: return@repeat
                tempos += uma.first
                if (ip == null) ip = uma.second
            }
            if (tempos.isEmpty()) return@withContext null
            // A primeira inclui achar o nome do servidor; a mediana a descarta.
            val mediana = tempos.sorted()[tempos.size / 2]
            val saltos = tempos.zipWithNext { a, b -> abs(a - b) }
            Medida(mediana, if (saltos.isEmpty()) 0.0 else saltos.average(), ip, interfaceDeRede(contexto))
        }

    private fun umaConexao(host: String, porta: Int): Pair<Double, String?>? = runCatching {
        Socket().use { soquete ->
            val endereco = InetSocketAddress(host, porta)
            val inicio = System.nanoTime()
            soquete.connect(endereco, 3000)
            val ms = (System.nanoTime() - inicio) / 1e6
            ms to endereco.address?.hostAddress?.substringBefore('%')
        }
    }.getOrNull()

    private fun interfaceDeRede(contexto: Context): String? {
        val cm = contexto.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return null
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Textos.get(R.string.vel_wifi)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Textos.get(R.string.vel_cabo)
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Textos.get(R.string.vel_celular)
            else -> null
        }
    }
}

// MARK: - Leitura

/** Os bytes que chegaram, contados por quem lê e lidos por quem mede. */
private class Contador {
    private var bytes = 0L
    private var _chegada = 0.0 to 0L
    private var _inicio: Double? = null
    private var _tropecos = 0

    @Volatile var parar = false
    @Volatile var terminou = false
    @Volatile var arquivo: String? = null
    @Volatile var erro: Throwable? = null

    val total: Long @Synchronized get() = bytes

    @Synchronized fun somar(n: Int) {
        bytes += n
        _chegada = TesteDeVelocidade.relogio() to bytes
    }

    /** Quando chegou o último pedaço, e o total até ali. */
    val chegada: Pair<Double, Long> @Synchronized get() = _chegada

    /** Quando os pedidos de leitura começaram (depois de achar o arquivo). */
    val inicioDaLeitura: Double? @Synchronized get() = _inicio
    @Synchronized fun marcarInicio() { if (_inicio == null) _inicio = TesteDeVelocidade.relogio() }

    /** Quantas vezes uma leitura caiu e recomeçou. */
    val tropecos: Int @Synchronized get() = _tropecos
    @Synchronized fun tropecar() { _tropecos++ }
}

private class ErroDoTeste(mensagem: String) : Exception(mensagem)

/** O servidor respondeu, mas recusou o pedido: não adianta insistir. */
private class Recusado(val codigo: Int) : Exception("HTTP $codigo")

/**
 * De onde vêm os bytes de cada tipo de servidor.
 *
 * Sempre duas leituras ao mesmo tempo, como os testes de velocidade
 * conhecidos: uma só deixa a conexão parada a cada ida e volta, e o número
 * sai mais baixo e mais instável do que a rede é — sobretudo pela internet.
 */
private object Fonte {

    /** Abaixo disto o arquivo acaba antes de o teste terminar. */
    private const val MINIMO = 16L shl 20
    /** Achou um desse tamanho, para de procurar. */
    private const val BASTANTE = 300L shl 20
    private const val LEITURAS_JUNTAS = 2
    /** Quantas vezes uma leitura pode cair e recomeçar antes de o teste desistir. */
    private const val TROPECOS_PERMITIDOS = 4

    /** Sem o cache do app e com prazo próprio: uma leitura parada é queda. */
    private val http: OkHttpClient by lazy {
        ContasDeRede.http.newBuilder()
            .cache(null)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    private fun semArquivo() = ErroDoTeste(Textos.get(R.string.vel_sem_arquivo))

    suspend fun ler(contexto: Context, alvo: AlvoDeTeste, contador: Contador) {
        alvo.smb?.let { return lerSmb(contexto, it, contador) }
        val conta = alvo.conta!!
        val segredo = ContasDeRede.get(contexto).segredo(conta)
        if (conta.tipo == ContaDeRede.Tipo.WEBDAV) lerWebDav(conta, segredo, contador)
        else lerMidia(conta, segredo, contador)
    }

    /** Roda as leituras juntas e só falha se todas desistirem sem ler nada. */
    private suspend fun juntas(contador: Contador, leitura: suspend (Int) -> Unit) {
        contador.marcarInicio()
        val erros = coroutineScope {
            (0 until LEITURAS_JUNTAS).map { k ->
                async {
                    try { leitura(k); null } catch (e: CancellationException) { throw e } catch (e: Throwable) { e }
                }
            }.awaitAll()
        }
        val ultimo = erros.filterNotNull().lastOrNull()
        if (ultimo != null && contador.total == 0L) throw ultimo
    }

    /**
     * Repete a leitura quando ela cai no meio: a queda entra no resultado
     * ("caiu 2 vezes"), mas não joga fora o que já foi medido.
     */
    private suspend fun insistindo(contador: Contador, passo: suspend () -> Unit) {
        var quedas = 0
        while (!contador.parar && coroutineContext.isActive) {
            try {
                passo()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (contador.parar) return
                if (e is Recusado || e is ErroDeServidor || e is ErroDoTeste) throw e
                quedas++
                contador.tropecar()
                if (quedas > TROPECOS_PERMITIDOS) throw e
                delay(150)
            }
        }
    }

    /** Um download que só conta os bytes, sem guardá-los. */
    private suspend fun baixar(pedido: Request, contador: Contador) = runInterruptible(Dispatchers.IO) {
        val chamada = http.newCall(pedido)
        chamada.execute().use { resposta ->
            if (resposta.code == 401 || resposta.code == 403) throw ErroDeServidor.http(resposta.code)
            if (!resposta.isSuccessful) throw Recusado(resposta.code)
            val corpo = resposta.body ?: throw Recusado(resposta.code)
            val entrada = corpo.byteStream()
            val buf = ByteArray(64 * 1024)
            while (!contador.parar) {
                val n = entrada.read(buf)
                if (n < 0) break
                contador.somar(n)
            }
        }
    }

    // MARK: WebDAV

    private suspend fun lerWebDav(conta: ContaDeRede, senha: String?, contador: Contador) {
        val dav = WebDav(conta, senha)
        val prazo = System.currentTimeMillis() + 10_000
        val fila = ArrayDeque(listOf(dav.raiz))
        var listadas = 0
        var melhor: WebDav.Entrada? = null
        while (fila.isNotEmpty() && listadas < 30 && System.currentTimeMillis() < prazo) {
            coroutineContext.ensureActive()
            val atual = fila.removeFirst()
            listadas++
            val itens = try {
                dav.listar(atual)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Senha errada ou endereço que não é WebDAV aparece já na
                // primeira pasta, e é isso que a pessoa precisa saber.
                if (listadas == 1) throw e
                continue
            }
            for (item in itens) {
                if (item.ehPasta) fila.addLast(item.caminho)
                else if ((item.tamanho ?: 0) > (melhor?.tamanho ?: 0)) melhor = item
            }
            if ((melhor?.tamanho ?: 0) >= BASTANTE) break
        }
        val arquivo = melhor?.takeIf { (it.tamanho ?: 0) >= MINIMO } ?: throw semArquivo()
        val tamanho = arquivo.tamanho ?: 0
        contador.arquivo = arquivo.nome
        // Cada leitura a partir de um ponto diferente; a segunda, do meio.
        // Ponto fixo, e não sorteado: com a criptografia do Nextcloud ligada,
        // começar no meio de um bloco faz o servidor decifrar antes de mandar.
        juntas(contador) { k ->
            val desde = if (k == 0) 0L else (tamanho / 2) - (tamanho / 2) % (1L shl 20)
            insistindo(contador) {
                val pedido = dav.pedidoDeLeitura(arquivo.caminho, desde)
                    ?: throw ErroDoTeste(Textos.get(R.string.erro_endereco_invalido))
                baixar(pedido, contador)
            }
        }
    }

    // MARK: Jellyfin e Emby

    /**
     * O teste de banda do próprio servidor (o que os apps oficiais usam para
     * escolher a qualidade); se ele não existir, o arquivo de um vídeo.
     */
    private suspend fun lerMidia(conta: ContaDeRede, token: String?, contador: Contador) {
        val servidor = ServidorDeMidia(conta, token)
        servidor.urlDoTesteDeBanda(50_000_000)?.let { url ->
            try {
                contador.arquivo = Textos.get(R.string.vel_teste_do_servidor)
                juntas(contador) {
                    insistindo(contador) { baixar(Request.Builder().url(url.toString()).build(), contador) }
                }
                return
            } catch (e: Recusado) {
                // Servidor sem o teste: segue para o vídeo.
                if (contador.total > 0) return
            }
        }
        val item = servidor.videoParaTeste() ?: throw semArquivo()
        val url = servidor.urlDoVideo(item.id) ?: throw semArquivo()
        contador.arquivo = item.nome
        juntas(contador) {
            insistindo(contador) { baixar(Request.Builder().url(url.toString()).build(), contador) }
        }
    }

    // MARK: SMB

    /**
     * O maior arquivo que este usuário consegue ler, num dos compartilhamentos
     * — quem lista os compartilhamentos é o VLC, como na navegação; quem lê é
     * o smbj, em blocos de 1 MB, como o player pede.
     */
    private suspend fun lerSmb(contexto: Context, servidor: SmbServer, contador: Contador) {
        val senha = SmbServerStore.get(contexto).password(servidor)
        val compartilhamentos = SmbBrowser.list(
            contexto, SmbBrowser.rootUri(servidor), SmbBrowser.credenciais(servidor, senha), timeoutMs = 10_000,
        ) ?: throw ErroDoTeste(Textos.get(R.string.vel_sem_resposta))
        val nomes = compartilhamentos.filter { it.isDirectory && !it.name.endsWith("$") }.map { it.name }
        if (nomes.isEmpty()) throw semArquivo()

        val prazo = System.currentTimeMillis() + 12_000
        var candidatos: List<Triple<String, String, Long>> = emptyList()
        var negado: Throwable? = null
        for (nome in nomes) {
            if (System.currentTimeMillis() > prazo) break
            val achados = try {
                runInterruptible(Dispatchers.IO) {
                    SmbMetadados.maioresArquivos(servidor, senha, nome, MINIMO, BASTANTE, prazo)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                negado = e
                continue
            }
            candidatos = (candidatos + achados.map { Triple(nome, it.first, it.second) }).sortedByDescending { it.third }
            if (candidatos.any { it.third >= BASTANTE }) break
        }
        if (candidatos.isEmpty()) {
            if (negado != null && (servidor.isGuest || servidor.username.isBlank())) {
                throw ErroDoTeste(Textos.get(R.string.vel_smb_convidado))
            }
            throw if (negado != null) ErroDoTeste(Textos.get(R.string.vel_smb_sem_permissao)) else semArquivo()
        }

        // O primeiro que abrir: o maior pode estar fechado para este usuário.
        var aberto: Triple<String, String, Long>? = null
        for (c in candidatos) {
            val ok = runCatching {
                runInterruptible(Dispatchers.IO) { SmbMetadados.leitor(servidor, senha, c.first, c.second).close() }
            }.isSuccess
            if (ok) { aberto = c; break }
        }
        val (share, caminho, tamanho) = aberto ?: throw ErroDoTeste(Textos.get(R.string.vel_smb_sem_permissao))
        contador.arquivo = caminho.substringAfterLast('/')

        juntas(contador) { k ->
            var posicao = if (k == 0) 0L else (tamanho / 2) - (tamanho / 2) % (1L shl 20)
            insistindo(contador) {
                runInterruptible(Dispatchers.IO) {
                    SmbMetadados.leitor(servidor, senha, share, caminho).use { leitor ->
                        while (!contador.parar) {
                            if (posicao >= tamanho) posicao = 0
                            val bloco = leitor.ler(posicao, 1 shl 20)
                            if (bloco.isEmpty()) throw java.io.IOException("SMB: leitura vazia")
                            posicao += bloco.size
                            contador.somar(bloco.size)
                        }
                    }
                }
            }
        }
    }
}
