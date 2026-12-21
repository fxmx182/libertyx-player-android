package com.mauricio.libertyx.rede

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.mauricio.libertyx.R
import com.mauricio.libertyx.core.MediaOrigin
import com.mauricio.libertyx.core.Prefs
import com.mauricio.libertyx.core.ResumeStore
import com.mauricio.libertyx.core.resumeKey
import com.mauricio.libertyx.core.Textos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Cliente de Jellyfin e Emby.
 *
 * O app lê só o catálogo pela API e toca o **arquivo original** pelo VLC. Num
 * servidor sem aceleração de vídeo isso muda tudo: o MKV com HEVC e áudio AC-3
 * sai do disco como está, sem o servidor converter nada, e a rolagem é a mesma
 * do arquivo local.
 */
class ServidorDeMidia(private val conta: ContaDeRede, private val token: String?) {

    data class Item(
        val id: String,
        val nome: String,
        val tipo: String,
        val ehPasta: Boolean,
        val tipoDeColecao: String?,
        /** Em segundos; o servidor conta em décimos de microssegundo. */
        val duracao: Double?,
        val ano: Int?,
        val numero: Int?,
        val criado: Long?,
        /** Episódio: a série de que ele faz parte — na busca, é o que o situa. */
        val serie: String? = null,
        val serieId: String? = null,
        val temporadaId: String? = null,
        /** O número da temporada do episódio. */
        val temporada: Int? = null,
        /** Onde a pessoa parou, em segundos, em qualquer aparelho. */
        val posicao: Double? = null,
        val visto: Boolean = false,
        /** Série ou temporada: quantos episódios faltam ver. */
        val naoVistos: Int? = null,
        /** Quando foi tocado pela última vez, em qualquer aparelho. */
        val ultimaVez: Long? = null,
        /** O coração do app do Jellyfin. */
        val favorito: Boolean = false,
        /** A pasta (ou temporada) onde o item está. */
        val paiId: String? = null,
    ) {
        /**
         * Episódio com o número na frente, filme com o ano: é como se acha o
         * que se procura numa lista longa.
         */
        val titulo: String
            get() = when {
                tipo == "Episode" && numero != null -> "$numero. $nome"
                tipo == "Movie" && ano != null -> "$nome ($ano)"
                else -> nome
            }

        val ehVideo: Boolean get() = !ehPasta && tipo in setOf("Movie", "Episode", "Video", "MusicVideo")

        /** De 0 a 1, só quando há o que retomar. */
        val progresso: Float?
            get() {
                val p = posicao ?: return null
                val d = duracao ?: return null
                return if (p > 0 && d > 0) (p / d).toFloat().coerceIn(0f, 1f) else null
            }
    }

    /** Bibliotecas do usuário (Filmes, Séries, Vídeos caseiros…). */
    suspend fun bibliotecas(): List<Item> {
        val itens = lista(pedir("/Users/$usuarioId/Views"))
        // Música, livros e fotos não têm o que fazer num player de vídeo.
        val fora = setOf("music", "books", "photos", "playlists", "livetv", "musicvideos")
        return itens.filter { it.tipoDeColecao !in fora }
    }

    /**
     * O que há dentro de uma biblioteca, série ou temporada.
     *
     * Bibliotecas de filmes e de séries são guardadas em pastas, mas quem
     * navega espera ver os filmes e as séries direto, não a estrutura de disco
     * — então elas são lidas de forma recursiva, filtradas pelo tipo.
     */
    suspend fun itens(pai: Item): List<Item> {
        val consulta = mutableListOf(
            "ParentId" to pai.id,
            "Fields" to "DateCreated",
            "SortBy" to "ParentIndexNumber,IndexNumber,SortName",
        )
        when (pai.tipoDeColecao) {
            "movies" -> consulta += listOf("Recursive" to "true", "IncludeItemTypes" to "Movie")
            "tvshows" -> consulta += listOf("Recursive" to "true", "IncludeItemTypes" to "Series")
        }
        return lista(pedir("/Users/$usuarioId/Items", consulta))
    }

    /** Filmes, séries e episódios cujo nome tem [termo], de todas as bibliotecas. */
    suspend fun buscar(termo: String): List<Item> = lista(
        pedir(
            "/Users/$usuarioId/Items",
            listOf(
                "searchTerm" to termo,
                "Recursive" to "true",
                "IncludeItemTypes" to "Movie,Series,Episode,Video,MusicVideo",
                "Fields" to "DateCreated",
                "Limit" to "40",
            ),
        )
    ).filter { it.ehVideo || it.tipo == "Series" }

    /** O que a pessoa começou e não terminou, do mais recente ao mais antigo. */
    suspend fun continuar(): List<Item> = lista(
        pedir(
            "/Users/$usuarioId/Items/Resume",
            listOf("Limit" to "24", "MediaTypes" to "Video", "Fields" to "DateCreated", "EnableUserData" to "true"),
        )
    ).filter { it.ehVideo }

    /** O próximo episódio de cada série que a pessoa está vendo. */
    suspend fun aSeguir(): List<Item> = lista(
        pedir(
            "/Shows/NextUp",
            listOf("UserId" to usuarioId, "Limit" to "24", "Fields" to "DateCreated", "EnableUserData" to "true"),
        )
    ).filter { it.ehVideo }

    /**
     * O que chegou por último numa biblioteca. Numa de séries o servidor
     * agrupa os episódios novos na série, como no app dele.
     */
    suspend fun recentes(biblioteca: Item): List<Item> = lista(
        pedirLista(
            "/Users/$usuarioId/Items/Latest",
            listOf("ParentId" to biblioteca.id, "Limit" to "16", "Fields" to "DateCreated", "EnableUserData" to "true"),
        )
    )

    /** Os episódios da temporada, na ordem: é a fila do "próximo" no player. */
    suspend fun temporada(episodio: Item): List<Item> {
        val serie = episodio.serieId ?: return listOf(episodio)
        val consulta = mutableListOf("UserId" to usuarioId, "Fields" to "DateCreated")
        episodio.temporadaId?.let { consulta += "SeasonId" to it }
        return lista(pedir("/Shows/$serie/Episodes", consulta)).filter { it.ehVideo }.ifEmpty { listOf(episodio) }
    }

    /**
     * O vídeo seguinte na ordem da série — passa para a temporada seguinte e
     * não depende do que já foi visto. É o "próximo" do player quando a fila
     * acaba (ela traz só a temporada, ou só o episódio aberto pelo Continuar).
     * Numa biblioteca de pastas, o vizinho na mesma pasta. `null` para filme
     * ou no último.
     */
    suspend fun episodioSeguinte(itemId: String): Item? {
        val atual = lista(JSONArray().put(pedir("/Users/$usuarioId/Items/$itemId"))).firstOrNull() ?: return null
        val serie = atual.serieId ?: return seguinteNaPasta(atual)
        // A lista começa no próprio episódio: dois itens bastam.
        val episodios = lista(
            pedir(
                "/Shows/$serie/Episodes",
                listOf(
                    "UserId" to usuarioId, "StartItemId" to itemId, "Limit" to "2",
                    "Fields" to "DateCreated", "EnableUserData" to "true",
                ),
            )
        ).filter { it.ehVideo }
        val posicao = episodios.indexOfFirst { it.id == itemId }.takeIf { it >= 0 } ?: return null
        return episodios.getOrNull(posicao + 1)
    }

    /**
     * Biblioteca de pastas ("Vídeos caseiros", "Mista"): o servidor não monta
     * série, e o vídeo vem como `Video`, sem `SeriesId`. O seguinte é o vizinho
     * na mesma pasta, na ordem em que as pastas do app mostram.
     */
    private suspend fun seguinteNaPasta(atual: Item): Item? {
        val pai = atual.paiId ?: return null
        if (!atual.ehVideo) return null
        val videos = lista(
            pedir(
                "/Users/$usuarioId/Items",
                listOf("ParentId" to pai, "Fields" to "DateCreated", "SortBy" to "ParentIndexNumber,IndexNumber,SortName"),
            )
        ).filter { it.ehVideo }
        val posicao = videos.indexOfFirst { it.id == atual.id }.takeIf { it >= 0 } ?: return null
        return videos.getOrNull(posicao + 1)
    }

    /**
     * O episódio que vem depois deste, pelo "A seguir" do servidor — que sabe
     * das outras temporadas e do que já foi visto em outro aparelho. `null`
     * para filme ou quando a série acabou.
     */
    suspend fun proximoEpisodio(itemId: String): Item? {
        val atual = lista(JSONArray().put(pedir("/Users/$usuarioId/Items/$itemId"))).firstOrNull() ?: return null
        val serie = atual.serieId ?: return null
        return lista(
            pedir(
                "/Shows/NextUp",
                listOf(
                    "UserId" to usuarioId, "SeriesId" to serie, "Limit" to "1",
                    "Fields" to "DateCreated", "EnableUserData" to "true",
                ),
            )
        ).firstOrNull { it.ehVideo && it.id != itemId }
    }

    /**
     * As legendas "externas" do vídeo: os `.srt` que o servidor achou ao lado
     * do arquivo, na pasta dele. As de dentro do arquivo o VLC já lê; estas
     * ele não vê, porque recebe só o vídeo.
     *
     * Cada uma como (nome do arquivo, texto). O nome leva o título que o
     * servidor dá à faixa — e "forced" quando ela é marcada como forçada, que
     * é como a regra da legenda a reconhece.
     */
    suspend fun legendasExternas(itemId: String): List<Pair<String, String>> {
        val json = pedir("/Users/$usuarioId/Items/$itemId", listOf("Fields" to "MediaSources,MediaStreams"))
        val fonte = json.optJSONArray("MediaSources")?.optJSONObject(0) ?: return emptyList()
        val fonteId = fonte.optString("Id").ifEmpty { itemId }
        val fluxos = fonte.optJSONArray("MediaStreams") ?: return emptyList()
        return (0 until fluxos.length()).mapNotNull { fluxos.optJSONObject(it) }
            .filter { it.optString("Type") == "Subtitle" && it.optBoolean("IsExternal") }
            .mapNotNull { fluxo ->
                val indice = fluxo.optInt("Index", -1).takeIf { it >= 0 } ?: return@mapNotNull null
                // O servidor converte qualquer legenda de texto para SRT; ASS
                // vem como ASS, para não perder cor e posição.
                val formato = when (fluxo.optString("Codec").lowercase()) {
                    "ass" -> "ass"
                    "ssa" -> "ssa"
                    else -> "srt"
                }
                val texto = runCatching {
                    pedirTexto("/Videos/$itemId/$fonteId/Subtitles/$indice/0/Stream.$formato", emptyList(), null)
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                var titulo = fluxo.optString("DisplayTitle").ifEmpty { fluxo.optString("Language") }.ifEmpty { "Legenda" }
                if (fluxo.optBoolean("IsForced") && !titulo.contains("forced", ignoreCase = true)) titulo += " forced"
                // O índice no nome: duas faixas com o mesmo título não se sobrescrevem.
                "${titulo.replace(Regex("[\\\\/:*?\"<>|]"), "_")} ($indice).$formato" to texto
            }
    }

    /**
     * Conta ao servidor o que está tocando, para o "Continuar assistindo" e o
     * "visto" valerem também no app dele, na TV e no navegador.
     *
     * [evento] é `null` no começo, `Progress` durante e `Stopped` no fim — e
     * é no `Stopped` perto do fim que o servidor marca como visto.
     */
    suspend fun informar(
        evento: String?, itemId: String, segundos: Double, pausado: Boolean, sessao: String,
        convertendo: Boolean = false,
    ) {
        val corpo = JSONObject()
            .put("ItemId", itemId)
            .put("MediaSourceId", itemId)
            .put("PositionTicks", (segundos.coerceAtLeast(0.0) * TICKS).toLong())
            .put("IsPaused", pausado)
            .put("CanSeek", true)
            .put("PlayMethod", if (convertendo) "Transcode" else "DirectPlay")
            .put("PlaySessionId", sessao)
        enviar("/Sessions/Playing" + evento?.let { "/$it" }.orEmpty(), corpo)
    }

    /**
     * A caixinha "Já reproduzido" do app do Jellyfin: marca ou desmarca o
     * item. Numa série ou temporada, vale para todos os episódios; e o
     * servidor zera onde parou, então o vídeo sai do "Continuar" dos dois
     * jeitos.
     */
    suspend fun marcarVisto(itemId: String, visto: Boolean) {
        pedirTexto("/Users/$usuarioId/PlayedItems/$itemId", emptyList(), JSONObject(), apagar = !visto)
    }

    /** O arquivo original, sem conversão (`static=true`). */
    fun urlDoVideo(id: String): Uri? =
        url("/Videos/$id/stream", listOf("static" to "true") + fonteNaConsulta(id) + chaveNaConsulta)

    /**
     * Imagem do item: `Thumb` e `Backdrop` são deitadas, como as capas do app;
     * `Primary` de filme é o cartaz em pé, e fica por último.
     */
    suspend fun imagem(
        id: String,
        tipos: List<String> = listOf("Thumb", "Backdrop", "Primary"),
        largura: Int = 480,
    ): Bitmap? = (baixarImagem(id, tipos, largura) as? ImagemBaixada.Pronta)?.bitmap

    /** A imagem, ou por que não veio: o servidor não tem (não adianta pedir de novo) ou o pedido caiu (adianta). */
    sealed interface ImagemBaixada {
        class Pronta(val bitmap: Bitmap) : ImagemBaixada
        data object NaoTem : ImagemBaixada
        data object Falhou : ImagemBaixada
    }

    suspend fun baixarImagem(id: String, tipos: List<String>, largura: Int): ImagemBaixada = withContext(Dispatchers.IO) {
        var caiu = false
        for (tipo in tipos) {
            val url = url("/Items/$id/Images/$tipo", listOf("maxWidth" to "$largura", "quality" to "80") + chaveNaConsulta)
                ?: continue
            // Cancelada (a capa saiu da tela) não é "sem imagem": sobe, e a
            // próxima vez que ela aparecer tenta de novo.
            coroutineContext.ensureActive()
            fun pedir() = runCatching {
                ContasDeRede.http.newCall(Request.Builder().url(url.toString()).build()).execute().use { r ->
                    r.code to (if (r.code == 200) r.body?.bytes() else null)
                }
            }.getOrNull()
            // Caiu no caminho: tenta o mesmo tipo mais uma vez. Antes passava
            // direto ao próximo, e um fundo que demorou virava o cartaz em pé
            // (pequeno no meio da tela) — ou nada.
            val resposta = pedir() ?: run { coroutineContext.ensureActive(); delay(600); pedir() }
            if (resposta == null) { caiu = true; break }
            val (codigo, bytes) = resposta
            val imagem = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            if (imagem != null) return@withContext ImagemBaixada.Pronta(imagem)
            // 404 = o servidor não tem este tipo: segue para o próximo. Outro
            // erro não diz nada sobre a imagem — não troca o fundo pelo cartaz.
            if (codigo != 404) { caiu = true; break }
        }
        if (caiu) ImagemBaixada.Falhou else ImagemBaixada.NaoTem
    }

    // MARK: Detalhes, séries, pessoas

    /** O que a página de um filme, episódio, série ou pessoa mostra. */
    class Detalhes(
        val sinopse: String?,
        val estreia: Long?,
        val nota: Double?,
        val classificacao: String?,
        val generos: List<String>,
        val pessoas: List<Pessoa>,
        val fluxos: List<Fluxo>,
        val nomeDaTemporada: String?,
        val trailersDaInternet: List<String>,
        val trailersNoDisco: Int,
        val extras: Int,
        /** "Imdb", "Tmdb"… — os números do item nos sites de onde vieram os dados. */
        val idsExternos: Map<String, String>,
        /** O logotipo e o fundo: do próprio item ou, num episódio, da série. */
        val logoDe: String?,
        val fundoDe: String?,
    ) {
        fun faixas(tipo: String): List<Fluxo> = fluxos.filter { it.tipo == tipo }
        fun pessoasCom(vararg tipos: String): List<Pessoa> = pessoas.filter { it.tipo in tipos }
    }

    data class Pessoa(val id: String, val nome: String, val papel: String?, val tipo: String)

    /** Uma faixa do arquivo como o servidor a leu: "1080p HEVC SDR", "Portuguese - AC3 - 5.1". */
    data class Fluxo(
        val tipo: String, val titulo: String, val indice: Int, val externo: Boolean, val padrao: Boolean,
        /** Para os selos da TV ("1080p", "HEVC", "DD+", "5.1"). */
        val codec: String = "", val altura: Int = 0, val canais: Int = 0, val faixaDinamica: String = "",
        val largura: Int = 0,
    )

    /** O item de novo (o "visto" e onde parou podem ter mudado) e os detalhes dele. */
    suspend fun detalhes(id: String): Pair<Item, Detalhes> {
        val o = pedir(
            "/Users/$usuarioId/Items/$id",
            listOf("Fields" to "Overview,People,Genres,MediaSources,MediaStreams,PremiereDate,DateCreated,RemoteTrailers,ProviderIds"),
        )
        val item = lista(JSONArray().put(o)).first()
        val fluxosSoltos = o.optJSONArray("MediaStreams")
        val fluxos = (fluxosSoltos?.takeIf { it.length() > 0 }
            ?: o.optJSONArray("MediaSources")?.optJSONObject(0)?.optJSONArray("MediaStreams") ?: JSONArray())
        val imagens = o.optJSONObject("ImageTags")
        val fundos = o.optJSONArray("BackdropImageTags")
        val ids = o.optJSONObject("ProviderIds")
        val detalhes = Detalhes(
            sinopse = o.optString("Overview").ifEmpty { null },
            estreia = data(o.optString("PremiereDate")),
            nota = o.optDouble("CommunityRating", 0.0).takeIf { it > 0 },
            classificacao = o.optString("OfficialRating").ifEmpty { null },
            generos = o.optJSONArray("Genres")?.let { g -> (0 until g.length()).map { g.optString(it) } }.orEmpty(),
            pessoas = o.optJSONArray("People")?.let { p ->
                (0 until p.length()).mapNotNull { p.optJSONObject(it) }.map {
                    Pessoa(it.optString("Id"), it.optString("Name"), it.optString("Role").ifEmpty { null }, it.optString("Type"))
                }
            }.orEmpty(),
            fluxos = (0 until fluxos.length()).mapNotNull { fluxos.optJSONObject(it) }.map { f ->
                Fluxo(
                    tipo = f.optString("Type"),
                    titulo = f.optString("DisplayTitle").ifEmpty {
                        listOf(f.optString("Language"), f.optString("Codec")).filter { it.isNotEmpty() }.joinToString(" - ")
                    },
                    indice = f.optInt("Index", -1),
                    externo = f.optBoolean("IsExternal"),
                    padrao = f.optBoolean("IsDefault"),
                    codec = f.optString("Codec"),
                    altura = f.optInt("Height", 0),
                    largura = f.optInt("Width", 0),
                    canais = f.optInt("Channels", 0),
                    faixaDinamica = f.optString("VideoRangeType").ifEmpty { f.optString("VideoRange") },
                )
            },
            nomeDaTemporada = o.optString("SeasonName").ifEmpty { null },
            trailersDaInternet = o.optJSONArray("RemoteTrailers")?.let { t ->
                (0 until t.length()).mapNotNull { t.optJSONObject(it)?.optString("Url")?.ifEmpty { null } }
            }.orEmpty(),
            trailersNoDisco = o.optInt("LocalTrailerCount", 0),
            extras = o.optInt("SpecialFeatureCount", 0),
            idsExternos = ids?.keys()?.asSequence()?.associateWith { ids.optString(it) }.orEmpty(),
            logoDe = if (imagens?.has("Logo") == true) id else o.optString("ParentLogoItemId").ifEmpty { null },
            fundoDe = if ((fundos?.length() ?: 0) > 0) id else o.optString("ParentBackdropItemId").ifEmpty { null },
        )
        return item to detalhes
    }

    suspend fun temporadas(serieId: String): List<Item> = lista(
        pedir("/Shows/$serieId/Seasons", listOf("UserId" to usuarioId, "Fields" to "DateCreated", "EnableUserData" to "true"))
    )

    suspend fun episodios(serieId: String, temporadaId: String): List<Item> = lista(
        pedir(
            "/Shows/$serieId/Episodes",
            listOf("UserId" to usuarioId, "SeasonId" to temporadaId, "Fields" to "DateCreated", "EnableUserData" to "true"),
        )
    ).filter { it.ehVideo }

    /** O episódio que a pessoa deve ver agora: o "A seguir" da série. */
    suspend fun proximoDaSerie(serieId: String): Item? = lista(
        pedir(
            "/Shows/NextUp",
            listOf("UserId" to usuarioId, "SeriesId" to serieId, "Limit" to "1", "Fields" to "DateCreated", "EnableUserData" to "true"),
        )
    ).firstOrNull { it.ehVideo }

    /** Os filmes e as séries de que a pessoa participou, do mais novo ao mais velho. */
    suspend fun obras(pessoaId: String): List<Item> = lista(
        pedir(
            "/Users/$usuarioId/Items",
            listOf(
                "PersonIds" to pessoaId, "Recursive" to "true", "IncludeItemTypes" to "Movie,Series",
                "SortBy" to "PremiereDate,ProductionYear,SortName", "SortOrder" to "Descending",
                "Fields" to "DateCreated", "EnableUserData" to "true",
            ),
        )
    )

    /** Filmes, séries e episódios marcados com o coração. */
    suspend fun favoritos(): List<Item> = lista(
        pedir(
            "/Users/$usuarioId/Items",
            listOf(
                "Filters" to "IsFavorite", "Recursive" to "true", "IncludeItemTypes" to "Movie,Series,Episode,Video",
                "SortBy" to "SortName", "Fields" to "DateCreated", "EnableUserData" to "true",
            ),
        )
    )

    suspend fun marcarFavorito(itemId: String, favorito: Boolean) {
        pedirTexto("/Users/$usuarioId/FavoriteItems/$itemId", emptyList(), JSONObject(), apagar = !favorito)
    }

    suspend fun generos(biblioteca: Item): List<String> = lista(
        pedir("/Genres", listOf("ParentId" to biblioteca.id, "UserId" to usuarioId, "SortBy" to "SortName"))
    ).map { it.nome }.filter { it.isNotEmpty() }

    /** Ordem e filtros de uma biblioteca, como no app do Jellyfin. */
    data class Filtro(
        val ordem: Ordem = Ordem.NOME,
        val decrescente: Boolean = false,
        val naoVistos: Boolean = false,
        val favoritos: Boolean = false,
        val genero: String? = null,
    ) {
        enum class Ordem(val campo: String) {
            NOME("SortName"), ADICIONADO("DateCreated"), LANCAMENTO("PremiereDate"),
            NOTA("CommunityRating"), ALEATORIO("Random"),
        }

        val ativo: Boolean get() = naoVistos || favoritos || genero != null || ordem != Ordem.NOME || decrescente
    }

    /** Uma biblioteca de filmes ou séries já ordenada e filtrada pelo servidor. */
    suspend fun itens(biblioteca: Item, filtro: Filtro): List<Item> {
        val consulta = mutableListOf(
            "ParentId" to biblioteca.id,
            "Recursive" to "true",
            "IncludeItemTypes" to if (biblioteca.tipoDeColecao == "tvshows") "Series" else "Movie",
            "SortBy" to if (filtro.ordem == Filtro.Ordem.NOME) "SortName" else "${filtro.ordem.campo},SortName",
            "SortOrder" to if (filtro.decrescente) "Descending" else "Ascending",
            "Fields" to "DateCreated",
            "EnableUserData" to "true",
        )
        val filtros = listOfNotNull("IsUnplayed".takeIf { filtro.naoVistos }, "IsFavorite".takeIf { filtro.favoritos })
        if (filtros.isNotEmpty()) consulta += "Filters" to filtros.joinToString(",")
        filtro.genero?.let { consulta += "Genres" to it }
        return lista(pedir("/Users/$usuarioId/Items", consulta))
    }

    // MARK: Trailers, extras, marcações

    suspend fun trailersNoDisco(id: String): List<Item> =
        lista(pedirLista("/Users/$usuarioId/Items/$id/LocalTrailers", emptyList()))

    suspend fun extras(id: String): List<Item> =
        lista(pedirLista("/Users/$usuarioId/Items/$id/SpecialFeatures", emptyList()))

    /** Um trecho marcado do vídeo — abertura, créditos, recapitulação — em segundos. */
    data class Segmento(val tipo: String, val inicio: Double, val fim: Double)

    /**
     * As marcações do vídeo (Jellyfin 10.10 em diante). Quem as cria é um
     * plugin do servidor — o Intro Skipper, por exemplo; sem ele a lista vem
     * vazia e o player só não oferece o "Pular".
     */
    suspend fun segmentos(id: String): List<Segmento> = runCatching {
        val itens = pedir("/MediaSegments/$id").optJSONArray("Items") ?: JSONArray()
        (0 until itens.length()).mapNotNull { itens.optJSONObject(it) }.map {
            Segmento(it.optString("Type"), it.optLong("StartTicks") / TICKS, it.optLong("EndTicks") / TICKS)
        }.filter { it.fim > it.inicio }
    }.getOrDefault(emptyList())

    /** Um capítulo do arquivo: onde começa e o nome que ele traz. */
    data class Capitulo(val inicio: Double, val nome: String)

    /** Os capítulos do vídeo — os risquinhos da barra — e a duração, que fecha o último. */
    suspend fun capitulos(id: String): Pair<List<Capitulo>, Double> = runCatching {
        val json = pedir("/Users/$usuarioId/Items/$id", listOf("Fields" to "Chapters"))
        val duracao = json.optLong("RunTimeTicks", 0) / TICKS
        val marcas = json.optJSONArray("Chapters") ?: JSONArray()
        val lista = (0 until marcas.length()).mapNotNull { marcas.optJSONObject(it) }.map {
            Capitulo(it.optLong("StartPositionTicks", 0) / TICKS, it.optString("Name"))
        }.sortedBy { it.inicio }
        lista to duracao
    }.getOrDefault(emptyList<Capitulo>() to 0.0)

    // MARK: Conversão

    /**
     * A versão convertida pelo servidor (ver [Qualidade]): uma lista HLS em
     * H.264 e AAC estéreo, no teto de bits pedido. O VLC do Android fala TLS
     * 1.3 e abre a lista direto, sem ponte.
     */
    fun urlDaConversao(id: String, kbps: Int, sessao: String, audio: Int?): Uri? {
        val largura = when {
            kbps >= 10_000 -> 1920
            kbps >= 4_000 -> 1280
            kbps >= 2_000 -> 960
            else -> 640
        }
        val consulta = fonteNaConsulta(id).toMutableList()
        consulta += listOf(
            "DeviceId" to idDoAparelho, "PlaySessionId" to sessao,
            "VideoCodec" to "h264", "AudioCodec" to "aac",
            "VideoBitrate" to "${maxOf(300_000, kbps * 1000 - 192_000)}", "AudioBitrate" to "192000",
            "MaxAudioChannels" to "2", "TranscodingMaxAudioChannels" to "2", "MaxWidth" to "$largura",
            "SegmentContainer" to "ts", "MinSegments" to "1", "BreakOnNonKeyFrames" to "true",
        )
        audio?.let { consulta += "AudioStreamIndex" to "$it" }
        return url("/Videos/$id/master.m3u8", consulta + chaveNaConsulta)
    }

    /** Desliga a conversão no servidor quando o vídeo fecha. */
    suspend fun pararConversao(sessao: String) {
        runCatching {
            pedirTexto("/Videos/ActiveEncodings", listOf("DeviceId" to idDoAparelho, "PlaySessionId" to sessao), null, apagar = true)
        }
    }

    // MARK: TV ao vivo

    /** Um canal da TV ao vivo do servidor, com o programa de agora. */
    data class Canal(val id: String, val nome: String, val numero: String?, val programa: Programa?)

    data class Programa(val nome: String, val inicio: Long?, val fim: Long?) {
        /** De 0 a 1: quanto do programa já passou. */
        fun andamento(agora: Long = System.currentTimeMillis()): Float? {
            val i = inicio ?: return null
            val f = fim ?: return null
            if (f <= i) return null
            return ((agora - i).toFloat() / (f - i)).coerceIn(0f, 1f)
        }
    }

    /** Vazio quando o servidor não tem TV ao vivo: aí o app não mostra a faixa. */
    suspend fun canais(limite: Int? = null): List<Canal> {
        val consulta = mutableListOf(
            "UserId" to usuarioId, "AddCurrentProgram" to "true", "EnableImages" to "true", "EnableUserData" to "false",
        )
        limite?.let { consulta += "Limit" to "$it" }
        val itens = pedir("/LiveTv/Channels", consulta).optJSONArray("Items") ?: JSONArray()
        return withContext(Dispatchers.Default) {
            (0 until itens.length()).mapNotNull { itens.optJSONObject(it) }.map { o ->
                val p = o.optJSONObject("CurrentProgram")
                Canal(
                    id = o.getString("Id"),
                    nome = o.optString("Name"),
                    numero = o.optString("Number").ifEmpty { o.optString("ChannelNumber") }.ifEmpty { null },
                    programa = p?.let {
                        Programa(it.optString("Name"), dataComFuso(it.optString("StartDate")), dataComFuso(it.optString("EndDate")))
                    },
                )
            }
        }
    }

    /**
     * O canal pronto para tocar: o servidor abre a transmissão e a entrega em
     * HLS. O perfil aceita H.264, HEVC e MPEG-2 com AAC, AC-3 e MP2 — o que a
     * TV aberta manda —, então ele só reempacota, sem converter o vídeo.
     */
    suspend fun abrirCanal(id: String): Triple<Uri, String, String?> {
        val perfil = JSONObject()
            .put("Name", "LibertyX Player")
            .put("MaxStreamingBitrate", 120_000_000)
            .put("DirectPlayProfiles", JSONArray())
            .put(
                "TranscodingProfiles", JSONArray().put(
                    JSONObject().put("Container", "ts").put("Type", "Video").put("Protocol", "hls")
                        .put("Context", "Streaming").put("VideoCodec", "h264,hevc,mpeg2video")
                        .put("AudioCodec", "aac,ac3,eac3,mp2,mp3").put("BreakOnNonKeyFrames", true)
                        .put("MinSegments", 1).put("MaxAudioChannels", "6")
                )
            )
            .put("CodecProfiles", JSONArray())
            .put("SubtitleProfiles", JSONArray().put(JSONObject().put("Format", "srt").put("Method", "External")))
        val corpo = JSONObject()
            .put("UserId", usuarioId).put("DeviceProfile", perfil).put("AutoOpenLiveStream", true)
            .put("EnableDirectPlay", false).put("EnableDirectStream", false).put("EnableTranscoding", true)
            .put("MaxStreamingBitrate", 120_000_000)
        val resposta = pedir(
            "/Items/$id/PlaybackInfo",
            listOf("UserId" to usuarioId, "AutoOpenLiveStream" to "true", "IsPlayback" to "true"),
            corpo,
        )
        val fonte = resposta.optJSONArray("MediaSources")?.optJSONObject(0)
        val caminho = fonte?.optString("TranscodingUrl")?.ifEmpty { null }
            ?: throw ErroDeServidor(Textos.get(R.string.erro_canal))
        val base = Uri.parse(conta.endereco.trimEnd('/') + caminho)
        val uri = base.buildUpon().apply { chaveNaConsulta.forEach { (k, v) -> appendQueryParameter(k, v) } }.build()
        val sessao = resposta.optString("PlaySessionId").ifEmpty { UUID.randomUUID().toString() }
        return Triple(uri, sessao, fonte.optString("LiveStreamId").ifEmpty { null })
    }

    /** Fecha a transmissão — sem isto o sintonizador ficaria ocupado com um canal que ninguém vê. */
    suspend fun fecharCanal(transmissao: String) {
        runCatching { pedirTexto("/LiveStreams/Close", listOf("LiveStreamId" to transmissao), JSONObject()) }
    }

    val contaId: String get() = conta.id

    private val usuarioId: String get() = conta.idNoServidor.orEmpty()

    /**
     * A fonte do vídeo. No Jellyfin o id da fonte é o do item (e a conversão
     * exige o parâmetro); no Emby é outro (`mediasource_…`) e o id do item ali
     * dá 400 — sem o parâmetro, o Emby usa a primeira fonte.
     */
    private fun fonteNaConsulta(id: String): List<Pair<String, String>> =
        if (conta.tipo == ContaDeRede.Tipo.EMBY) emptyList() else listOf("MediaSourceId" to id)

    // MARK: Teste de velocidade

    /**
     * Bytes ao acaso que o próprio servidor manda para medir a banda — o
     * mesmo pedido que os apps oficiais fazem para escolher a qualidade. O
     * Jellyfin aceita até 100 MB por pedido.
     */
    fun urlDoTesteDeBanda(bytes: Int): Uri? =
        url("/Playback/BitrateTest", listOf("Size" to "$bytes") + chaveNaConsulta)

    /**
     * Um vídeo qualquer da biblioteca, para ler o arquivo original quando o
     * servidor não tem o teste de banda.
     */
    suspend fun videoParaTeste(): Item? = lista(
        pedir(
            "/Users/$usuarioId/Items",
            listOf("Recursive" to "true", "IncludeItemTypes" to "Movie,Episode", "SortBy" to "Random", "Limit" to "1"),
        )
    ).firstOrNull()

    /** O Jellyfin novo lê `ApiKey`; o Emby, `api_key`. Os dois servem aos dois. */
    private val chaveNaConsulta: List<Pair<String, String>>
        get() = token?.let { listOf("ApiKey" to it, "api_key" to it) }.orEmpty()

    private val cabecalho: String
        get() = buildString {
            append("MediaBrowser Client=\"LibertyX Player\", Device=\"Android\", ")
            append("DeviceId=\"$idDoAparelho\", Version=\"1.0\"")
            token?.let { append(", Token=\"$it\"") }
        }

    private fun url(caminho: String, consulta: List<Pair<String, String>> = emptyList()): Uri? {
        val base = conta.endereco.trimEnd('/')
        val uri = Uri.parse(base + caminho)
        if (uri.scheme == null) return null
        return uri.buildUpon().apply { consulta.forEach { (k, v) -> appendQueryParameter(k, v) } }.build()
    }

    private suspend fun pedir(
        caminho: String,
        consulta: List<Pair<String, String>> = emptyList(),
        corpo: JSONObject? = null,
    ): JSONObject {
        val texto = pedirTexto(caminho, consulta, corpo)
        // A biblioteca inteira pode ter megabytes: lida na thread da tela,
        // travaria a rolagem e o foco da TV enquanto chega.
        return withContext(Dispatchers.Default) {
            runCatching { JSONObject(texto) }.getOrElse { throw naoEhServidor() }
        }
    }

    /** O `Latest` responde com a lista solta, sem o `Items` em volta. */
    private suspend fun pedirLista(caminho: String, consulta: List<Pair<String, String>>): JSONArray {
        val texto = pedirTexto(caminho, consulta, null)
        return withContext(Dispatchers.Default) {
            runCatching { JSONArray(texto) }.getOrElse { throw naoEhServidor() }
        }
    }

    /** Um aviso: o servidor responde sem corpo (204), e não há o que ler. */
    private suspend fun enviar(caminho: String, corpo: JSONObject) {
        pedirTexto(caminho, emptyList(), corpo)
    }

    private fun naoEhServidor() = ErroDeServidor(Textos.get(R.string.erro_nao_e_servidor, conta.tipo.nome))

    private suspend fun pedirTexto(
        caminho: String,
        consulta: List<Pair<String, String>>,
        corpo: JSONObject?,
        apagar: Boolean = false,
    ): String = withContext(Dispatchers.IO) {
        val url = url(caminho, consulta) ?: throw ErroDeServidor(Textos.get(R.string.erro_endereco_invalido))
        val pedido = Request.Builder().url(url.toString())
            // O Jellyfin lê `Authorization`; o Emby, `X-Emby-Authorization`.
            .header("Authorization", cabecalho)
            .header("X-Emby-Authorization", cabecalho)
            .header("Accept", "application/json")
            .apply {
                if (apagar) delete()
                else corpo?.let { post(it.toString().toRequestBody("application/json".toMediaType())) }
            }
            .build()
        ContasDeRede.http.newCall(pedido).execute().use { resposta ->
            if (resposta.code == 404) throw naoEhServidor()
            if (!resposta.isSuccessful) throw ErroDeServidor.http(resposta.code)
            resposta.body?.string().orEmpty()
        }
    }

    private suspend fun lista(json: JSONObject): List<Item> = lista(json.optJSONArray("Items") ?: JSONArray())

    private suspend fun lista(itens: JSONArray): List<Item> = withContext(Dispatchers.Default) {
        val lidos = (0 until itens.length()).map { i ->
            val o = itens.getJSONObject(i)
            val usuario = o.optJSONObject("UserData")
            Item(
                id = o.getString("Id"),
                nome = o.optString("Name"),
                tipo = o.optString("Type"),
                ehPasta = o.optBoolean("IsFolder"),
                tipoDeColecao = o.optString("CollectionType").ifEmpty { null },
                duracao = o.optLong("RunTimeTicks", 0).takeIf { it > 0 }?.let { it / TICKS },
                ano = o.optInt("ProductionYear", 0).takeIf { it > 0 },
                numero = if (o.has("IndexNumber")) o.optInt("IndexNumber") else null,
                criado = data(o.optString("DateCreated")),
                serie = o.optString("SeriesName").ifEmpty { null },
                serieId = o.optString("SeriesId").ifEmpty { null },
                temporadaId = o.optString("SeasonId").ifEmpty { null },
                temporada = if (o.has("ParentIndexNumber")) o.optInt("ParentIndexNumber") else null,
                posicao = usuario?.optLong("PlaybackPositionTicks", 0)?.takeIf { it > 0 }?.let { it / TICKS },
                visto = usuario?.optBoolean("Played") == true,
                naoVistos = usuario?.optInt("UnplayedItemCount", 0)?.takeIf { it > 0 },
                ultimaVez = usuario?.optString("LastPlayedDate")?.let(::data),
                favorito = usuario?.optBoolean("IsFavorite") == true,
                paiId = o.optString("ParentId").ifEmpty { null },
            )
        }
        lembrarOndeParou(lidos)
        lidos
    }

    /**
     * Toda lista que chega do servidor diz onde a pessoa parou em cada vídeo.
     * Guardar isso junto das marcas do aparelho é o que faz o "Você parou
     * em…" do player valer para o que foi visto na TV ou no navegador.
     */
    private fun lembrarOndeParou(itens: List<Item>) {
        val doServidor = itens.mapNotNull { item ->
            val quando = item.ultimaVez ?: return@mapNotNull null
            if (!item.ehVideo) return@mapNotNull null
            val chave = MediaOrigin.Midia(conta.id, item.id).resumeKey
            ResumeStore.DoServidor(chave, item.posicao, item.duracao ?: 0.0, quando, item.visto)
        }
        if (doServidor.isNotEmpty()) ResumeStore.get(Textos.app).mesclar(doServidor)
    }

    private fun data(texto: String): Long? = texto.takeIf { it.length >= 19 }
        ?.let { runCatching { formatoDeData().parse(it.take(19))?.time }.getOrNull() }

    /** O guia vem em UTC, com o "Z" no fim — os segundos bastam. */
    private fun dataComFuso(texto: String): Long? = data(texto)

    companion object {
        private val TIPOS_DE_CAPITULO = listOf(
            "Intro" to Regex("""(?i)\b(op|opening|intro|introduction|abertura|apertura|theme song|title sequence)\b"""),
            "Outro" to Regex("""(?i)\b(ed|ending|credits?|end credits|cr[ée]ditos|outro|encerramento)\b"""),
            "Preview" to Regex("""(?i)\b(preview|next episode|next time|pr[ée]via|trailer)\b"""),
            "Recap" to Regex("""(?i)\b(recap|previously|resumo|anteriormente)\b"""),
        )
        private val FIM_DA_PREVIA = Regex("""(?i)\bpreview end\b""")

        /**
         * Os trechos que dá para pular, pelo nome dos capítulos: "Opening",
         * "OP", "Credits", "Ending", "Preview"… É o que o servidor faria com
         * um plugin de marcações; sem ele, o nome que o próprio arquivo dá ao
         * capítulo já diz o que é. Capítulo genérico ("Chapter 3") não vira nada.
         */
        fun segmentosDosCapitulos(capitulos: List<Capitulo>, duracao: Double): List<Segmento> {
            if (duracao <= 0) return emptyList()
            return capitulos.mapIndexedNotNull { i, capitulo ->
                // "Preview End": é onde a prévia acaba, não uma prévia.
                if (FIM_DA_PREVIA.containsMatchIn(capitulo.nome)) return@mapIndexedNotNull null
                val tipo = TIPOS_DE_CAPITULO.firstOrNull { it.second.containsMatchIn(capitulo.nome) }?.first
                    ?: return@mapIndexedNotNull null
                val fim = capitulos.getOrNull(i + 1)?.inicio ?: duracao
                val tamanho = fim - capitulo.inicio
                // Um "capítulo" de metade do vídeo não é abertura nem crédito.
                if (tamanho < 5 || tamanho > maxOf(240.0, duracao * 0.25)) return@mapIndexedNotNull null
                Segmento(tipo, capitulo.inicio, fim)
            }
        }

        /** O servidor conta o tempo em décimos de microssegundo. */
        private const val TICKS = 10_000_000.0

        /** O servidor lista os aparelhos conectados por este id. */
        private val idDoAparelho: String by lazy {
            val prefs = Prefs.get(Textos.app)
            prefs.getString("libertyx.idDoAparelho", null)
                ?: UUID.randomUUID().toString().also { prefs.edit().putString("libertyx.idDoAparelho", it).apply() }
        }

        /** Sete casas de fração e fuso no fim: só os segundos interessam para ordenar. */
        private fun formatoDeData() = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }

        /**
         * Entra com usuário e senha e devolve o id do usuário e o token.
         *
         * A senha não fica guardada: o token basta para tudo e pode ser
         * revogado no painel do servidor sem trocar a senha.
         */
        /** Os usuários que o servidor mostra na tela de entrada — para escolher sem digitar. */
        suspend fun usuariosVisiveis(conta: ContaDeRede): List<String> = runCatching {
            val texto = ServidorDeMidia(conta, null).pedirTexto("/Users/Public", emptyList(), null)
            val lista = JSONArray(texto)
            (0 until lista.length()).mapNotNull { lista.optJSONObject(it)?.optString("Name")?.ifEmpty { null } }
        }.getOrDefault(emptyList())

        /** O código do Quick Connect e o segredo para esperar a aprovação. */
        suspend fun iniciarQuickConnect(conta: ContaDeRede): Pair<String, String> {
            // Sem conexão (IOException) sobe como está: quem chama tenta o outro endereço.
            val resposta = try {
                ServidorDeMidia(conta, null).pedir("/QuickConnect/Initiate", corpo = JSONObject())
            } catch (e: ErroDeServidor) {
                throw ErroDeServidor(Textos.get(R.string.erro_quick_connect))
            }
            val codigo = resposta.optString("Code")
            val segredo = resposta.optString("Secret")
            if (codigo.isEmpty() || segredo.isEmpty()) throw ErroDeServidor(Textos.get(R.string.erro_quick_connect))
            return codigo to segredo
        }

        /** Espera a aprovação e entra. Devolve o nome, o id do usuário e o token. */
        suspend fun esperarQuickConnect(conta: ContaDeRede, segredo: String): Triple<String, String, String> {
            val servidor = ServidorDeMidia(conta, null)
            while (true) {
                kotlinx.coroutines.delay(3_000)
                val estado = servidor.pedir("/QuickConnect/Connect", listOf("Secret" to segredo))
                if (estado.optBoolean("Authenticated")) break
            }
            val resposta = servidor.pedir("/Users/AuthenticateWithQuickConnect", corpo = JSONObject().put("Secret", segredo))
            val usuario = resposta.optJSONObject("User")
            return Triple(usuario?.optString("Name").orEmpty(), usuario?.optString("Id").orEmpty(), resposta.optString("AccessToken"))
        }

        suspend fun entrar(conta: ContaDeRede, senha: String): Pair<String, String> {
            val resposta = ServidorDeMidia(conta, null).pedir(
                "/Users/AuthenticateByName",
                corpo = JSONObject().put("Username", conta.usuario).put("Pw", senha),
            )
            val usuario = resposta.optJSONObject("User")?.optString("Id").orEmpty()
            val token = resposta.optString("AccessToken")
            if (usuario.isEmpty() || token.isEmpty()) {
                throw ErroDeServidor(Textos.get(R.string.erro_nao_e_servidor, conta.tipo.nome))
            }
            return usuario to token
        }
    }
}
