package com.mauricio.libertyx.iptv

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import com.mauricio.libertyx.R
import com.mauricio.libertyx.core.MediaOrigin
import com.mauricio.libertyx.core.Prefs
import com.mauricio.libertyx.core.RegistroDeErros
import com.mauricio.libertyx.core.Textos
import com.mauricio.libertyx.rede.ContaDeRede
import com.mauricio.libertyx.rede.ContasDeRede
import com.mauricio.libertyx.rede.ErroDeServidor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.Reader
import java.util.concurrent.TimeUnit

// MARK: - O que uma lista traz

/**
 * Um canal ao vivo. O [id] é `live:<stream_id>` no Xtream e `m3u:<hash do
 * endereço>` na M3U — estável entre leituras, para os favoritos sobreviverem a
 * uma lista que mudou de ordem.
 */
data class CanalIptv(
    val id: String,
    val nome: String,
    val grupo: String,
    val logo: String?,
    /** O canal no guia de programação (`tvg-id`, `epg_channel_id`). */
    val guia: String?,
    val numero: Int?,
    /** Só na M3U: o endereço do canal. No Xtream ele é montado na hora (leva usuário e senha). */
    val url: String?,
)

/** Um filme, ou uma série inteira. `movie:<id>.<ext>` e `serie:<id>` no Xtream; `m3uv:<hash>` na M3U. */
data class ObraIptv(
    val id: String,
    val nome: String,
    val grupo: String,
    val capa: String?,
    val nota: Double?,
    val url: String?,
)

/** Um episódio de série do Xtream: `series:<id>.<ext>`. */
data class EpisodioIptv(
    val id: String,
    val temporada: Int,
    val numero: Int,
    val titulo: String,
    val capa: String?,
    val sinopse: String?,
    val duracao: Double?,
)

/** Um programa do guia, com início e fim em milissegundos. */
data class ProgramaIptv(val inicio: Long, val fim: Long, val titulo: String, val descricao: String?) {
    fun andamento(agora: Long = System.currentTimeMillis()): Float {
        val total = fim - inicio
        if (total <= 0) return 0f
        return ((agora - inicio).toFloat() / total).coerceIn(0f, 1f)
    }

    fun horario(context: Context): String {
        val f = android.text.format.DateFormat.getTimeFormat(context)
        return f.format(java.util.Date(inicio)) + " – " + f.format(java.util.Date(fim))
    }
}

/** Tudo o que se leu de uma conta, guardado em disco para abrir na hora. */
class ListaIptv(
    val canais: List<CanalIptv> = emptyList(),
    val filmes: List<ObraIptv> = emptyList(),
    val series: List<ObraIptv> = emptyList(),
    /** Na ordem do provedor. */
    val gruposDeCanais: List<String> = emptyList(),
    val gruposDeFilmes: List<String> = emptyList(),
    val gruposDeSeries: List<String> = emptyList(),
    /** O guia que a própria lista indica (`url-tvg` da M3U, `xmltv.php`). */
    val guia: String? = null,
    val lidaEm: Long = System.currentTimeMillis(),
    /** Xtream: quando a assinatura vence. */
    val vence: Long? = null,
) {
    val canalPorId: Map<String, CanalIptv> by lazy { canais.associateBy { it.id } }
}

/**
 * O guia lido: programas por canal do XMLTV (id em minúsculas) e, para os
 * canais sem `tvg-id`, o id achado pelo nome.
 */
class GuiaIptv(
    val programas: Map<String, List<ProgramaIptv>> = emptyMap(),
    val porNome: Map<String, String> = emptyMap(),
    val lidoEm: Long = System.currentTimeMillis(),
)

/** Canal de TV: não tem começo, fim nem onde parou. */
val MediaOrigin.ehAoVivo: Boolean
    get() = this is MediaOrigin.Iptv && Iptv.ehAoVivo(item)

// MARK: - Erros

class ErroIptv(mensagem: String, val tipo: Tipo, val codigo: Int = 0) : IOException(mensagem) {
    enum class Tipo { HTTP, NAO_EH_XTREAM, LISTA_VAZIA, ASSINATURA, SEM_ENDERECO }

    companion object {
        fun http(codigo: Int) = ErroIptv(ErroDeServidor.http(codigo).message ?: "HTTP $codigo", Tipo.HTTP, codigo)
        fun naoEhXtream() = ErroIptv(Textos.get(R.string.iptv_erro_nao_xtream), Tipo.NAO_EH_XTREAM)
        fun listaVazia() = ErroIptv(Textos.get(R.string.iptv_erro_lista_vazia), Tipo.LISTA_VAZIA)
        fun assinatura(estado: String) = ErroIptv(Textos.get(R.string.iptv_erro_assinatura, estado), Tipo.ASSINATURA)
        fun semEndereco() = ErroIptv(Textos.get(R.string.iptv_erro_sem_endereco), Tipo.SEM_ENDERECO)
    }
}

// MARK: - Como chegar à lista

/**
 * O jeito de ler uma conta IPTV. Sem usuário, a conta é uma lista M3U e o
 * endereço dela (que costuma levar usuário e senha) fica no cofre; com
 * usuário, é Xtream Codes e o cofre guarda a senha.
 */
sealed interface FonteIptv {
    data class Xtream(val servidores: List<String>, val usuario: String, val senha: String) : FonteIptv
    data class M3u(val url: String) : FonteIptv
    /** Lista vinda de um arquivo, guardada dentro do app (ver [Iptv.arquivoDaLista]). */
    data class Arquivo(val arquivo: File) : FonteIptv

    companion object {
        /** No cofre, no lugar do endereço: `arquivo:<nome dentro do app>`. */
        const val PREFIXO_DE_ARQUIVO = "arquivo:"

        fun da(context: Context, conta: ContaDeRede, segredo: String? = null): FonteIptv? {
            val s = segredo ?: ContasDeRede.get(context).segredo(conta).orEmpty()
            if (conta.usuario.isEmpty()) {
                if (s.startsWith(PREFIXO_DE_ARQUIVO)) return Arquivo(Iptv.arquivoDaLista(context, s))
                return if (s.startsWith("http://", true) || s.startsWith("https://", true)) M3u(s) else null
            }
            val servidores = (listOf(conta.endereco) + conta.reservas).map(XtreamApi::normalizar).filter { it.isNotEmpty() }
            return Xtream(servidores, conta.usuario, s)
        }
    }
}

// MARK: - Xtream Codes

/**
 * A API do Xtream Codes, que quase todo provedor de IPTV usa:
 * `player_api.php` para entrar e listar, e um endereço por canal ou filme com
 * usuário e senha no caminho.
 */
class XtreamApi(
    val base: String,
    val usuario: String,
    val senha: String,
    /** Formato dos canais ao vivo: "ts" ou "m3u8" (ver [ContaDeRede.formato]). */
    val formato: String = "ts",
    val agente: String? = null,
) {
    companion object {
        /**
         * `exemplo.com:80/` → `http://exemplo.com:80`. Aceita também o endereço
         * colado inteiro, com `player_api.php` ou `get.php`.
         */
        fun normalizar(texto: String): String {
            var t = texto.trim()
            if (t.isEmpty()) return ""
            if (!t.startsWith("http://", true) && !t.startsWith("https://", true)) t = "http://$t"
            val u = runCatching { Uri.parse(t) }.getOrNull() ?: return t
            var caminho = u.path.orEmpty()
            for (fim in listOf("player_api.php", "get.php", "xmltv.php")) {
                if (caminho.endsWith(fim)) caminho = caminho.dropLast(fim.length)
            }
            caminho = caminho.trimEnd('/')
            val esquema = u.scheme?.lowercase() ?: "http"
            return "$esquema://${u.encodedAuthority.orEmpty()}$caminho"
        }

        /**
         * Uma lista colada que na verdade é do Xtream (`get.php?username=…`):
         * vira conta Xtream, que traz filmes, séries e guia.
         */
        fun daLista(texto: String): Triple<String, String, String>? {
            val u = runCatching { Uri.parse(texto.trim()) }.getOrNull() ?: return null
            if (u.path?.endsWith("get.php") != true) return null
            val usuario = u.getQueryParameter("username")?.takeIf { it.isNotEmpty() } ?: return null
            val senha = u.getQueryParameter("password") ?: return null
            return Triple(normalizar(texto), usuario, senha)
        }
    }

    fun api(acao: String?, extra: List<Pair<String, String>> = emptyList()): String {
        val b = Uri.parse("$base/player_api.php").buildUpon()
            .appendQueryParameter("username", usuario)
            .appendQueryParameter("password", senha)
        if (acao != null) b.appendQueryParameter("action", acao)
        extra.forEach { (k, v) -> b.appendQueryParameter(k, v) }
        return b.build().toString()
    }

    val guia: String
        get() = Uri.parse("$base/xmltv.php").buildUpon()
            .appendQueryParameter("username", usuario)
            .appendQueryParameter("password", senha)
            .build().toString()

    /** O endereço de um canal, filme ou episódio. */
    fun url(item: String): String? {
        val u = Uri.encode(usuario)
        val s = Uri.encode(senha)
        return when {
            item.startsWith("live:") -> "$base/live/$u/$s/${item.removePrefix("live:")}.${if (formato == "m3u8") "m3u8" else "ts"}"
            item.startsWith("movie:") -> "$base/movie/$u/$s/${item.removePrefix("movie:")}"
            item.startsWith("series:") -> "$base/series/$u/$s/${item.removePrefix("series:")}"
            else -> null
        }
    }

    private fun <T> pedir(url: String, prazoS: Long, ler: (Reader) -> T): T {
        val pedido = Request.Builder().url(url).header("User-Agent", agente ?: "LibertyX").build()
        val cliente = Iptv.http.newBuilder().callTimeout(prazoS, TimeUnit.SECONDS).build()
        cliente.newCall(pedido).execute().use { resposta ->
            if (!resposta.isSuccessful) throw ErroIptv.http(resposta.code)
            val corpo = resposta.body ?: throw ErroIptv.naoEhXtream()
            return try {
                ler(corpo.charStream())
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                // JSON que não é JSON: página de erro, servidor que não é Xtream.
                throw ErroIptv.naoEhXtream()
            }
        }
    }

    private fun objeto(acao: String?, extra: List<Pair<String, String>> = emptyList(), prazoS: Long = 30): JSONObject =
        pedir(api(acao, extra), prazoS) { r ->
            val texto = r.readText()
            runCatching { JSONObject(texto) }.getOrElse { throw ErroIptv.naoEhXtream() }
        }

    /**
     * Uma lista grande (milhares de canais ou filmes) lida em fluxo, objeto a
     * objeto, guardando só os campos simples. Resposta que não é lista (o
     * provedor sem filmes responde `{}`) vira lista vazia.
     */
    private fun listaDeObjetos(acao: String, prazoS: Long = 90): List<Map<String, String>> =
        pedir(api(acao), prazoS) { r ->
            val leitor = JsonReader(r).apply { isLenient = true }
            val saida = ArrayList<Map<String, String>>()
            if (leitor.peek() != JsonToken.BEGIN_ARRAY) return@pedir saida
            leitor.beginArray()
            while (leitor.hasNext()) {
                if (leitor.peek() != JsonToken.BEGIN_OBJECT) { leitor.skipValue(); continue }
                saida += lerObjetoRaso(leitor)
            }
            leitor.endArray()
            saida
        }

    /** Entra e devolve o vencimento da assinatura (ms), se o provedor disser. */
    fun entrar(): Long? {
        val json = objeto(null, prazoS = 15)
        val info = json.optJSONObject("user_info") ?: throw ErroIptv.naoEhXtream()
        if (J.texto(info.opt("auth")) == "0") throw ErroIptv.http(401)
        val estado = J.texto(info.opt("status"))
        if (estado != null && !estado.equals("active", true)) throw ErroIptv.assinatura(estado)
        // Quantas telas a conta permite e quantas o provedor vê abertas: é o
        // que explica canal que só abre na segunda tentativa (a conexão do
        // canal anterior ainda conta lá por alguns segundos).
        J.inteiro(info.opt("max_connections"))?.let { maximo ->
            RegistroDeErros.anotar("iptv: o provedor vê ${J.inteiro(info.opt("active_cons")) ?: 0} de $maximo conexões em uso")
        }
        return J.numero(info.opt("exp_date"))?.takeIf { it > 0 }?.let { (it * 1000).toLong() }
    }

    fun lerTudo(): ListaIptv {
        val vence = entrar()

        val (gruposAoVivo, nomesAoVivo) = categorias("get_live_categories")
        val canais = listaDeObjetos("get_live_streams").mapNotNull { c ->
            val id = c["stream_id"] ?: return@mapNotNull null
            val nome = c["name"] ?: return@mapNotNull null
            CanalIptv(
                id = "live:$id", nome = nome, grupo = c["category_id"]?.let { nomesAoVivo[it] }.orEmpty(),
                logo = c["stream_icon"], guia = c["epg_channel_id"], numero = J.inteiro(c["num"]), url = null,
            )
        }

        // Filmes e séries são opcionais: provedor só de canais responde vazio
        // ou com erro, e isso não impede a TV ao vivo.
        var filmes = emptyList<ObraIptv>()
        var gruposDeFilmes = emptyList<String>()
        runCatching {
            val (grupos, nomes) = categorias("get_vod_categories")
            filmes = listaDeObjetos("get_vod_streams").mapNotNull { f ->
                val id = f["stream_id"] ?: return@mapNotNull null
                val nome = f["name"] ?: return@mapNotNull null
                val ext = f["container_extension"] ?: "mp4"
                ObraIptv("movie:$id.$ext", nome, f["category_id"]?.let { nomes[it] }.orEmpty(), f["stream_icon"], J.numero(f["rating"]), null)
            }
            gruposDeFilmes = grupos
        }.onFailure { RegistroDeErros.anotar("iptv: filmes não vieram (${it.message})") }

        var series = emptyList<ObraIptv>()
        var gruposDeSeries = emptyList<String>()
        runCatching {
            val (grupos, nomes) = categorias("get_series_categories")
            series = listaDeObjetos("get_series").mapNotNull { s ->
                val id = s["series_id"] ?: return@mapNotNull null
                val nome = s["name"] ?: return@mapNotNull null
                ObraIptv("serie:$id", nome, s["category_id"]?.let { nomes[it] }.orEmpty(), s["cover"], J.numero(s["rating"]), null)
            }
            gruposDeSeries = grupos
        }.onFailure { RegistroDeErros.anotar("iptv: séries não vieram (${it.message})") }

        return ListaIptv(
            canais = canais, filmes = filmes, series = series,
            gruposDeCanais = gruposAoVivo, gruposDeFilmes = gruposDeFilmes, gruposDeSeries = gruposDeSeries,
            guia = guia, vence = vence,
        )
    }

    private fun categorias(acao: String): Pair<List<String>, Map<String, String>> {
        val ordem = ArrayList<String>()
        val nomes = HashMap<String, String>()
        for (c in listaDeObjetos(acao, 30)) {
            val id = c["category_id"] ?: continue
            val nome = c["category_name"] ?: continue
            nomes[id] = nome
            ordem += nome
        }
        return ordem to nomes
    }

    fun episodios(serie: String): List<EpisodioIptv> {
        val id = serie.removePrefix("serie:")
        val json = objeto("get_series_info", listOf("series_id" to id))
        // `episodes` vem como objeto por temporada, ou às vezes como lista de listas.
        val brutos = ArrayList<JSONObject>()
        when (val ep = json.opt("episodes")) {
            is JSONObject -> ep.keys().forEach { k ->
                val l = ep.optJSONArray(k) ?: return@forEach
                for (i in 0 until l.length()) l.optJSONObject(i)?.let(brutos::add)
            }
            is JSONArray -> for (i in 0 until ep.length()) {
                val l = ep.optJSONArray(i) ?: continue
                for (j in 0 until l.length()) l.optJSONObject(j)?.let(brutos::add)
            }
        }
        return brutos.mapNotNull { e ->
            val eid = J.texto(e.opt("id")) ?: return@mapNotNull null
            val info = e.optJSONObject("info")
            val ext = J.texto(e.opt("container_extension")) ?: "mp4"
            val numero = J.inteiro(e.opt("episode_num")) ?: 0
            EpisodioIptv(
                id = "series:$eid.$ext",
                temporada = J.inteiro(e.opt("season")) ?: 1,
                numero = numero,
                titulo = J.texto(e.opt("title")) ?: Textos.get(R.string.iptv_episodio_n, numero),
                capa = J.texto(info?.opt("movie_image")),
                sinopse = J.texto(info?.opt("plot")),
                duracao = J.numero(info?.opt("duration_secs")),
            )
        }.sortedWith(compareBy({ it.temporada }, { it.numero }))
    }
}

/** Um objeto JSON, só com os campos de valor simples; o resto é pulado. */
private fun lerObjetoRaso(leitor: JsonReader): Map<String, String> {
    val campos = HashMap<String, String>(16)
    leitor.beginObject()
    while (leitor.hasNext()) {
        val nome = leitor.nextName()
        when (leitor.peek()) {
            JsonToken.STRING, JsonToken.NUMBER -> {
                val v = leitor.nextString().trim()
                if (v.isNotEmpty()) campos[nome] = v
            }
            JsonToken.BOOLEAN -> campos[nome] = if (leitor.nextBoolean()) "1" else "0"
            else -> leitor.skipValue()
        }
    }
    leitor.endObject()
    return campos
}

/** O JSON do Xtream é inconsistente: o mesmo campo vem como texto num provedor e como número no outro. */
object J {
    fun texto(v: Any?): String? = when (v) {
        is String -> v.trim().takeIf { it.isNotEmpty() && it != "null" }
        is Int, is Long -> v.toString()
        is Number -> v.toDouble().let { if (it == Math.floor(it) && Math.abs(it) < 1e15) it.toLong().toString() else it.toString() }
        else -> null
    }

    fun numero(v: Any?): Double? = when (v) {
        is Number -> v.toDouble()
        is String -> v.trim().toDoubleOrNull()
        else -> null
    }?.takeIf { it.isFinite() }

    fun inteiro(v: Any?): Int? = numero(v)?.takeIf { Math.abs(it) < 2e9 }?.toInt()
}

// MARK: - Lista M3U

object LeitorM3U {

    private val extensoesDeVideo = setOf("mp4", "mkv", "avi", "mov", "m4v", "wmv", "flv", "webm", "mpg", "mpeg")

    fun ler(leitor: BufferedReader): ListaIptv {
        val canais = ArrayList<CanalIptv>()
        val filmes = ArrayList<ObraIptv>()
        val gruposDeCanais = LinkedHashSet<String>()
        val gruposDeFilmes = LinkedHashSet<String>()
        val idsVistos = HashSet<String>()
        var guia: String? = null
        var viuExtinf = false

        var pendenteNome: String? = null
        var pendenteAttrs: Map<String, String> = emptyMap()
        var pendenteGrupo: String? = null

        while (true) {
            val bruta = leitor.readLine() ?: break
            val linha = bruta.trim().removePrefix("﻿")
            if (linha.isEmpty()) continue
            if (linha.startsWith("#EXTM3U")) {
                val a = atributos(linha)
                (a["url-tvg"] ?: a["x-tvg-url"])?.let { guia = it.split(',').first().trim() }
                continue
            }
            if (linha.startsWith("#EXTINF")) {
                viuExtinf = true
                val (cabeca, nome) = separarNome(linha)
                pendenteNome = nome
                pendenteAttrs = atributos(cabeca)
                pendenteGrupo = null
                continue
            }
            if (linha.startsWith("#EXTGRP:")) {
                pendenteGrupo = linha.substring(8).trim()
                continue
            }
            if (linha.startsWith("#")) continue
            val nomeLido = pendenteNome ?: continue
            pendenteNome = null

            val a = pendenteAttrs
            val grupo = a["group-title"] ?: pendenteGrupo ?: ""
            val nome = nomeLido.ifEmpty { a["tvg-name"] ?: linha }
            val chave = hash(linha)
            val semConsulta = linha.substringBefore('?').substringBefore('#')
            val ext = semConsulta.substringAfterLast('/').substringAfterLast('.', "").lowercase()
            val ehVideo = ext in extensoesDeVideo || linha.contains("/movie/") || linha.contains("/series/")
            if (ehVideo) {
                val id = "m3uv:$chave"
                if (!idsVistos.add(id)) continue
                filmes += ObraIptv(id, nome, grupo, a["tvg-logo"], null, linha)
                gruposDeFilmes += grupo
            } else {
                val id = "m3u:$chave"
                if (!idsVistos.add(id)) continue
                canais += CanalIptv(id, nome, grupo, a["tvg-logo"], a["tvg-id"], a["tvg-chno"]?.toIntOrNull(), linha)
                gruposDeCanais += grupo
            }
        }
        if (!viuExtinf || (canais.isEmpty() && filmes.isEmpty())) throw ErroIptv.listaVazia()
        return ListaIptv(
            canais = canais, filmes = filmes,
            gruposDeCanais = gruposDeCanais.toList(), gruposDeFilmes = gruposDeFilmes.toList(),
            guia = guia,
        )
    }

    /** `#EXTINF:-1 tvg-id="x" group-title="a, b",Nome` → (atributos, "Nome"). A vírgula é a primeira fora de aspas. */
    private fun separarNome(linha: String): Pair<String, String> {
        var dentro = false
        for (i in linha.indices) {
            val c = linha[i]
            if (c == '"') dentro = !dentro
            if (c == ',' && !dentro) return linha.substring(0, i) to linha.substring(i + 1).trim()
        }
        return linha to ""
    }

    /** Os pares `chave="valor"` de uma linha. */
    fun atributos(linha: String): Map<String, String> {
        val saida = HashMap<String, String>()
        var i = 0
        while (i < linha.length) {
            if (linha[i] != '=' || i + 1 >= linha.length || linha[i + 1] != '"') { i++; continue }
            var k = i - 1
            while (k >= 0 && linha[k] != ' ' && linha[k] != ':') k--
            val chave = linha.substring(k + 1, i).lowercase()
            var j = i + 2
            while (j < linha.length && linha[j] != '"') j++
            val valor = linha.substring(i + 2, minOf(j, linha.length)).trim()
            if (chave.isNotEmpty() && valor.isNotEmpty()) saida[chave] = valor
            i = j + 1
        }
        return saida
    }

    /** FNV-1a de 64 bits: o id do item não pode levar o endereço, que traz usuário e senha. */
    fun hash(texto: String): String {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (b in texto.toByteArray()) {
            h = h xor (b.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        return java.lang.Long.toUnsignedString(h, 16)
    }
}

// MARK: - O guarda-tudo

/**
 * As listas, os guias e os favoritos de cada conta IPTV, na memória (estado
 * do Compose, para as telas se refazerem) e no disco (para abrir na hora).
 */
object Iptv {

    val http: OkHttpClient by lazy {
        ContasDeRede.http.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** Para o que deve terminar mesmo com a tela fechada: baixar o guia depois de salvar a conta. */
    val escopo = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)

    val listas = mutableStateMapOf<String, ListaIptv>()
    val guias = mutableStateMapOf<String, GuiaIptv>()
    val favoritos = mutableStateMapOf<String, List<String>>()
    val lendoGuia = mutableStateOf(setOf<String>())

    private lateinit var app: Context

    private fun iniciar(context: Context) {
        if (!::app.isInitialized) app = context.applicationContext
    }

    private fun pasta(context: Context): File = File(context.cacheDir, "iptv").apply { mkdirs() }

    private fun arquivo(context: Context, conta: ContaDeRede, nome: String) = File(pasta(context), "${conta.id}-$nome.json")

    /**
     * Onde fica a lista de uma conta de arquivo: na pasta do app, e não no
     * cache, que o Android apaga quando falta espaço.
     */
    fun arquivoDaLista(context: Context, segredo: String): File {
        val nome = segredo.removePrefix(FonteIptv.PREFIXO_DE_ARQUIVO).substringAfterLast('/')
        return File(File(context.filesDir, "listas-iptv").apply { mkdirs() }, nome)
    }

    fun ehAoVivo(item: String) = item.startsWith("live:") || item.startsWith("m3u:")

    // MARK: Lista

    /** A lista na memória ou, na primeira vez, a do disco — lida fora da linha principal. */
    suspend fun lista(context: Context, conta: ContaDeRede): ListaIptv? {
        iniciar(context)
        listas[conta.id]?.let { return it }
        val lida = withContext(Dispatchers.IO) { runCatching { Disco.lerLista(arquivo(context, conta, "lista")) }.getOrNull() }
        if (lida != null && listas[conta.id] == null) listas[conta.id] = lida
        return listas[conta.id]
    }

    /** Lê a lista do provedor e guarda. Sem [forcar], só se a guardada tem mais de 12 horas. */
    suspend fun atualizar(context: Context, conta: ContaDeRede, forcar: Boolean = false) {
        if (!forcar) {
            val atual = lista(context, conta)
            if (atual != null && System.currentTimeMillis() - atual.lidaEm < 12 * 3600_000L) return
        }
        guardar(context, conta, ler(context, conta))
    }

    /** Lê a lista sem guardar — é também o teste do cadastro. */
    suspend fun ler(context: Context, conta: ContaDeRede, segredo: String? = null): ListaIptv = withContext(Dispatchers.IO) {
        when (val fonte = FonteIptv.da(context, conta, segredo) ?: throw ErroIptv.naoEhXtream()) {
            is FonteIptv.M3u -> {
                val pedido = Request.Builder().url(fonte.url).header("User-Agent", conta.agenteIptv ?: "LibertyX").build()
                http.newBuilder().callTimeout(120, TimeUnit.SECONDS).build().newCall(pedido).execute().use { r ->
                    if (!r.isSuccessful) throw ErroIptv.http(r.code)
                    val corpo = r.body ?: throw ErroIptv.listaVazia()
                    LeitorM3U.ler(corpo.charStream().buffered())
                }
            }
            is FonteIptv.Arquivo -> fonte.arquivo.bufferedReader().use { LeitorM3U.ler(it) }
            is FonteIptv.Xtream -> comServidor(context, conta, segredo) { it.lerTudo() }
        }
    }

    /** Guarda a lista já lida, para a conta abrir na hora. */
    suspend fun guardar(context: Context, conta: ContaDeRede, nova: ListaIptv) {
        iniciar(context)
        withContext(Dispatchers.Main) { listas[conta.id] = nova }
        withContext(Dispatchers.IO) {
            runCatching { Disco.gravarLista(arquivo(context, conta, "lista"), nova) }
                .onFailure { RegistroDeErros.problema("iptv: não gravou a lista (${it.message})") }
        }
    }

    /** Traz do disco o que já foi lido da conta. */
    suspend fun preparar(context: Context, conta: ContaDeRede) {
        carregarFavoritos(context, conta)
        lista(context, conta)
        guia(context, conta)
    }

    // MARK: Servidor que responde

    private fun chaveDoAtivo(conta: ContaDeRede) = "iptv.servidor.${conta.id}"

    /** O endereço do Xtream que respondeu por último. */
    private fun servidorAtivo(context: Context, conta: ContaDeRede): String? =
        Prefs.get(context).getString(chaveDoAtivo(conta), null)

    fun xtream(context: Context, conta: ContaDeRede): XtreamApi? {
        val fonte = FonteIptv.da(context, conta) as? FonteIptv.Xtream ?: return null
        val primeiro = fonte.servidores.firstOrNull() ?: return null
        val ativo = servidorAtivo(context, conta)?.takeIf { it in fonte.servidores } ?: primeiro
        return XtreamApi(ativo, fonte.usuario, fonte.senha, conta.formato ?: "ts", conta.agenteIptv)
    }

    /**
     * Faz o trabalho no endereço que respondeu por último e, se ele não
     * conecta, nos outros da conta, na ordem. O que funcionar passa a ser o
     * ativo — inclusive para tocar.
     */
    suspend fun <T> comServidor(
        context: Context,
        conta: ContaDeRede,
        segredo: String? = null,
        trabalho: (XtreamApi) -> T,
    ): T = withContext(Dispatchers.IO) {
        val fonte = FonteIptv.da(context, conta, segredo) as? FonteIptv.Xtream
        if (fonte == null || fonte.servidores.isEmpty()) throw ErroIptv.naoEhXtream()
        val ativo = servidorAtivo(context, conta)
        val ordem = (listOfNotNull(ativo?.takeIf { it in fonte.servidores }) + fonte.servidores.filter { it != ativo })
        var ultimo: Throwable = ErroIptv.naoEhXtream()
        for ((i, base) in ordem.withIndex()) {
            try {
                val r = trabalho(XtreamApi(base, fonte.usuario, fonte.senha, conta.formato ?: "ts", conta.agenteIptv))
                if (base != ativo) {
                    Prefs.get(context).edit().putString(chaveDoAtivo(conta), base).apply()
                    if (ordem.size > 1) RegistroDeErros.anotar("iptv: endereço ativo trocado (${i + 1} de ${ordem.size})")
                }
                return@withContext r
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (!valeTentarOutro(e)) throw e
                ultimo = e
            }
        }
        throw ultimo
    }

    /** Erro de endereço (não conecta, não responde, não é Xtream): vale tentar o próximo. Senha recusada ou conta vencida, não. */
    private fun valeTentarOutro(e: Throwable): Boolean = when (e) {
        is ErroIptv -> when (e.tipo) {
            ErroIptv.Tipo.NAO_EH_XTREAM -> true
            ErroIptv.Tipo.HTTP -> e.codigo >= 500 || e.codigo == 404
            else -> false
        }
        is IOException -> true
        else -> false
    }

    // MARK: Tocar

    /** O endereço para o VLC. Síncrono: usa a lista já na memória (a tela da conta a carregou). */
    fun url(context: Context, origem: MediaOrigin.Iptv): Uri? {
        val conta = ContasDeRede.get(context).byId(origem.contaId) ?: return null
        val item = origem.item
        if (item.startsWith("m3u:") || item.startsWith("m3uv:")) {
            val l = listas[conta.id] ?: runCatching { Disco.lerLista(arquivo(context, conta, "lista")) }.getOrNull()?.also { listas[conta.id] = it }
            val texto = l?.canalPorId?.get(item)?.url ?: l?.filmes?.firstOrNull { it.id == item }?.url
            return texto?.let(Uri::parse)
        }
        return xtream(context, conta)?.url(item)?.let(Uri::parse)
    }

    /**
     * Antes de reabrir um canal: confere que o endereço ativo responde e, se
     * não, acha outro da conta. Também registra quantas conexões o provedor
     * vê abertas.
     */
    suspend fun garantirServidor(context: Context, contaId: String) {
        val conta = ContasDeRede.get(context).byId(contaId) ?: return
        if (conta.tipo != ContaDeRede.Tipo.IPTV || conta.usuario.isEmpty()) return
        runCatching { comServidor(context, conta) { it.entrar() } }
    }

    suspend fun episodios(context: Context, conta: ContaDeRede, serie: String): List<EpisodioIptv> =
        comServidor(context, conta) { it.episodios(serie) }

    // MARK: Guia

    suspend fun guia(context: Context, conta: ContaDeRede): GuiaIptv? {
        guias[conta.id]?.let { return it }
        val lido = withContext(Dispatchers.IO) { runCatching { Disco.lerGuia(arquivo(context, conta, "guia")) }.getOrNull() }
        if (lido != null && guias[conta.id] == null) guias[conta.id] = lido
        return guias[conta.id]
    }

    /** Do guia já na memória — pode ser chamado ao desenhar. */
    fun programas(conta: ContaDeRede, canal: CanalIptv): List<ProgramaIptv> {
        val g = guias[conta.id] ?: return emptyList()
        canal.guia?.lowercase()?.let { id -> g.programas[id]?.let { return it } }
        g.porNome[GuiaXmltv.chaveDeNome(canal.nome)]?.let { id -> return g.programas[id].orEmpty() }
        return emptyList()
    }

    fun agora(conta: ContaDeRede, canal: CanalIptv, momento: Long = System.currentTimeMillis()): ProgramaIptv? =
        programas(conta, canal).firstOrNull { it.inicio <= momento && it.fim > momento }

    /** Baixa o guia da conta, se há um e o guardado tem mais de 6 horas. */
    suspend fun atualizarGuia(context: Context, conta: ContaDeRede, forcar: Boolean = false) {
        if (conta.id in lendoGuia.value) return
        val l = lista(context, conta) ?: return
        if (!forcar) {
            val g = guia(context, conta)
            if (g != null && System.currentTimeMillis() - g.lidoEm < 6 * 3600_000L) return
        }
        val endereco = conta.guia?.takeIf { it.isNotBlank() } ?: xtream(context, conta)?.guia ?: l.guia ?: return
        lendoGuia.value = lendoGuia.value + conta.id
        try {
            val canais = l.canais
            val ids = canais.mapNotNullTo(HashSet()) { it.guia?.lowercase() }
            val nomes = canais.filter { it.guia == null }.mapTo(HashSet()) { GuiaXmltv.chaveDeNome(it.nome) }
            val lido = withContext(Dispatchers.IO) { GuiaXmltv.baixar(endereco, ids, nomes, pasta(context)) }
            guias[conta.id] = lido
            withContext(Dispatchers.IO) { runCatching { Disco.gravarGuia(arquivo(context, conta, "guia"), lido) } }
            RegistroDeErros.anotar("iptv: guia com ${lido.programas.size} canais")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            RegistroDeErros.problema("iptv: guia não leu: ${e.message}")
        } finally {
            lendoGuia.value = lendoGuia.value - conta.id
        }
    }

    // MARK: Favoritos

    private fun chaveDosFavoritos(id: String) = "iptv.favoritos.$id"

    fun carregarFavoritos(context: Context, conta: ContaDeRede): List<String> {
        favoritos[conta.id]?.let { return it }
        val f = Prefs.get(context).getString(chaveDosFavoritos(conta.id), null).orEmpty().split('\n').filter { it.isNotEmpty() }
        favoritos[conta.id] = f
        return f
    }

    fun ehFavorito(conta: ContaDeRede, id: String) = favoritos[conta.id]?.contains(id) == true

    fun alternarFavorito(context: Context, conta: ContaDeRede, id: String) {
        val f = carregarFavoritos(context, conta)
        val novos = if (id in f) f - id else f + id
        favoritos[conta.id] = novos
        Prefs.get(context).edit().putString(chaveDosFavoritos(conta.id), novos.joinToString("\n")).apply()
    }

    // MARK: Limpeza

    /** A conta saiu: some o que foi guardado dela. */
    fun esquecer(context: Context, id: String) {
        listas.remove(id)
        guias.remove(id)
        favoritos.remove(id)
        for (nome in listOf("lista", "guia")) File(pasta(context), "$id-$nome.json").delete()
        arquivoDaLista(context, "$id.m3u").delete()
        Prefs.get(context).edit()
            .remove("iptv.servidor.$id").remove(chaveDosFavoritos(id)).remove("iptv.grupo.$id")
            .apply()
    }
}

// MARK: - Disco

/**
 * Lista e guia em JSON, escritos e lidos em fluxo: uma lista grande chega a
 * dezenas de MB, e montar tudo como objetos do org.json dobraria a memória.
 */
private object Disco {

    fun gravarLista(destino: File, l: ListaIptv) {
        val tmp = File(destino.path + ".tmp")
        JsonWriter(tmp.bufferedWriter()).use { w ->
            w.beginObject()
            w.name("v").value(1)
            w.name("lidaEm").value(l.lidaEm)
            l.vence?.let { w.name("vence").value(it) }
            l.guia?.let { w.name("guia").value(it) }
            w.name("gc"); textos(w, l.gruposDeCanais)
            w.name("gf"); textos(w, l.gruposDeFilmes)
            w.name("gs"); textos(w, l.gruposDeSeries)
            w.name("canais").beginArray()
            for (c in l.canais) {
                w.beginArray().value(c.id).value(c.nome).value(c.grupo).value(c.logo).value(c.guia)
                if (c.numero != null) w.value(c.numero.toLong()) else w.nullValue()
                w.value(c.url).endArray()
            }
            w.endArray()
            w.name("filmes"); obras(w, l.filmes)
            w.name("series"); obras(w, l.series)
            w.endObject()
        }
        tmp.renameTo(destino)
    }

    private fun textos(w: JsonWriter, l: List<String>) {
        w.beginArray(); l.forEach { w.value(it) }; w.endArray()
    }

    private fun obras(w: JsonWriter, l: List<ObraIptv>) {
        w.beginArray()
        for (o in l) {
            w.beginArray().value(o.id).value(o.nome).value(o.grupo).value(o.capa)
            if (o.nota != null) w.value(o.nota) else w.nullValue()
            w.value(o.url).endArray()
        }
        w.endArray()
    }

    fun lerLista(origem: File): ListaIptv? {
        if (!origem.exists()) return null
        JsonReader(origem.bufferedReader()).use { r ->
            var lidaEm = 0L
            var vence: Long? = null
            var guia: String? = null
            var gc = emptyList<String>()
            var gf = emptyList<String>()
            var gs = emptyList<String>()
            val canais = ArrayList<CanalIptv>()
            var filmes = emptyList<ObraIptv>()
            var series = emptyList<ObraIptv>()
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "lidaEm" -> lidaEm = r.nextLong()
                    "vence" -> vence = r.nextLong()
                    "guia" -> guia = r.nextString()
                    "gc" -> gc = lerTextos(r)
                    "gf" -> gf = lerTextos(r)
                    "gs" -> gs = lerTextos(r)
                    "canais" -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            r.beginArray()
                            val id = r.nextString(); val nome = r.nextString(); val grupo = r.nextString()
                            val logo = talvez(r); val g = talvez(r)
                            val numero = if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else r.nextInt()
                            val url = talvez(r)
                            r.endArray()
                            canais += CanalIptv(id, nome, grupo, logo, g, numero, url)
                        }
                        r.endArray()
                    }
                    "filmes" -> filmes = lerObras(r)
                    "series" -> series = lerObras(r)
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return ListaIptv(canais, filmes, series, gc, gf, gs, guia, lidaEm, vence)
        }
    }

    private fun talvez(r: JsonReader): String? =
        if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else r.nextString()

    private fun lerTextos(r: JsonReader): List<String> {
        val l = ArrayList<String>()
        r.beginArray(); while (r.hasNext()) l += r.nextString(); r.endArray()
        return l
    }

    private fun lerObras(r: JsonReader): List<ObraIptv> {
        val l = ArrayList<ObraIptv>()
        r.beginArray()
        while (r.hasNext()) {
            r.beginArray()
            val id = r.nextString(); val nome = r.nextString(); val grupo = r.nextString()
            val capa = talvez(r)
            val nota = if (r.peek() == JsonToken.NULL) { r.nextNull(); null } else r.nextDouble()
            val url = talvez(r)
            r.endArray()
            l += ObraIptv(id, nome, grupo, capa, nota, url)
        }
        r.endArray()
        return l
    }

    fun gravarGuia(destino: File, g: GuiaIptv) {
        val tmp = File(destino.path + ".tmp")
        JsonWriter(tmp.bufferedWriter()).use { w ->
            w.beginObject()
            w.name("lidoEm").value(g.lidoEm)
            w.name("porNome").beginObject()
            g.porNome.forEach { (k, v) -> w.name(k).value(v) }
            w.endObject()
            w.name("programas").beginObject()
            for ((canal, lista) in g.programas) {
                w.name(canal).beginArray()
                for (p in lista) w.beginArray().value(p.inicio).value(p.fim).value(p.titulo).value(p.descricao).endArray()
                w.endArray()
            }
            w.endObject()
            w.endObject()
        }
        tmp.renameTo(destino)
    }

    fun lerGuia(origem: File): GuiaIptv? {
        if (!origem.exists()) return null
        JsonReader(origem.bufferedReader()).use { r ->
            var lidoEm = 0L
            val porNome = HashMap<String, String>()
            val programas = HashMap<String, List<ProgramaIptv>>()
            r.beginObject()
            while (r.hasNext()) {
                when (r.nextName()) {
                    "lidoEm" -> lidoEm = r.nextLong()
                    "porNome" -> {
                        r.beginObject(); while (r.hasNext()) porNome[r.nextName()] = r.nextString(); r.endObject()
                    }
                    "programas" -> {
                        r.beginObject()
                        while (r.hasNext()) {
                            val canal = r.nextName()
                            val l = ArrayList<ProgramaIptv>()
                            r.beginArray()
                            while (r.hasNext()) {
                                r.beginArray()
                                val ini = r.nextLong(); val fim = r.nextLong(); val t = r.nextString(); val d = talvez(r)
                                r.endArray()
                                l += ProgramaIptv(ini, fim, t, d)
                            }
                            r.endArray()
                            programas[canal] = l
                        }
                        r.endObject()
                    }
                    else -> r.skipValue()
                }
            }
            r.endObject()
            return GuiaIptv(programas, porNome, lidoEm)
        }
    }
}
