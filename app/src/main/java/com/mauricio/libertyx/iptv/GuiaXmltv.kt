package com.mauricio.libertyx.iptv

import android.util.Xml
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * O guia de programação no formato XMLTV, que é o que todo provedor de IPTV
 * oferece (o `xmltv.php` do Xtream, o `url-tvg` da M3U).
 *
 * O arquivo pode passar de 100 MB, quase sempre em gzip: baixa para o disco e
 * lê em fluxo (descompactando no caminho), guardando só os canais da lista e
 * só de 3 horas atrás a 30 horas à frente.
 */
object GuiaXmltv {

    fun baixar(endereco: String, ids: Set<String>, nomes: Set<String>, pasta: File): GuiaIptv {
        val bruto = File(pasta, "guia-${UUID.randomUUID()}.baixado")
        try {
            val pedido = Request.Builder().url(endereco).header("User-Agent", "LibertyX").build()
            Iptv.http.newBuilder().callTimeout(180, TimeUnit.SECONDS).build().newCall(pedido).execute().use { r ->
                if (!r.isSuccessful) throw ErroIptv.http(r.code)
                val corpo = r.body ?: throw ErroIptv.listaVazia()
                bruto.outputStream().use { saida -> corpo.byteStream().copyTo(saida, 256 * 1024) }
            }
            val agora = System.currentTimeMillis()
            return abrir(bruto).use { ler(it, ids, nomes, agora - 3 * 3600_000L, agora + 30 * 3600_000L) }
        } finally {
            bruto.delete()
        }
    }

    /** O arquivo, descompactado no caminho se vier em gzip. */
    private fun abrir(arquivo: File): InputStream {
        val entrada = BufferedInputStream(arquivo.inputStream(), 256 * 1024)
        entrada.mark(2)
        val a = entrada.read()
        val b = entrada.read()
        entrada.reset()
        return if (a == 0x1f && b == 0x8b) BufferedInputStream(GZIPInputStream(entrada, 256 * 1024), 256 * 1024) else entrada
    }

    private val marcas = listOf("fhd", "uhd", "4k", "hd", "sd", "h265", "hevc")

    /** O nome do canal sem o que varia de uma lista para outra: maiúsculas, espaços, "HD", "FHD", pontuação, acentos. */
    fun chaveDeNome(nome: String): String {
        var t = Normalizer.normalize(nome.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        for (m in marcas) t = t.replace(m, "")
        return t.filter { it.isLetterOrDigit() }
    }

    fun ler(entrada: InputStream, ids: Set<String>, nomes: Set<String>, de: Long, ate: Long): GuiaIptv {
        val programas = HashMap<String, ArrayList<ProgramaIptv>>()
        val porNome = HashMap<String, String>()
        val desejados = HashSet(ids)

        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        // Guia de provedor traz &nbsp; e outras entidades de HTML: o modo
        // tolerante do leitor do Android segue em frente em vez de parar.
        runCatching { p.setFeature("http://xmlpull.org/v1/doc/features.html#relaxed", true) }
        p.setInput(entrada, null)

        var canalDoXml: String? = null
        var atualCanal: String? = null
        var atualInicio = 0L
        var atualFim = 0L
        var titulo = ""
        var descricao = ""

        try {
            var evento = p.eventType
            while (evento != XmlPullParser.END_DOCUMENT) {
                when (evento) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "channel" -> canalDoXml = p.getAttributeValue(null, "id")?.lowercase()
                        "display-name" -> {
                            val c = canalDoXml
                            if (c != null && nomes.isNotEmpty()) {
                                val chave = chaveDeNome(p.nextText())
                                if (chave in nomes && chave !in porNome) {
                                    porNome[chave] = c
                                    desejados += c
                                }
                            }
                        }
                        "programme" -> {
                            val canal = p.getAttributeValue(null, "channel")?.lowercase()
                            val ini = p.getAttributeValue(null, "start")?.let(::data)
                            val fim = p.getAttributeValue(null, "stop")?.let(::data)
                            if (canal != null && canal in desejados && ini != null && fim != null && fim > de && ini < ate) {
                                atualCanal = canal; atualInicio = ini; atualFim = fim
                                titulo = ""; descricao = ""
                            } else {
                                atualCanal = null
                            }
                        }
                        "title" -> if (atualCanal != null && titulo.isEmpty()) titulo = p.nextText().trim()
                        "desc" -> if (atualCanal != null && descricao.isEmpty()) descricao = p.nextText().trim()
                    }
                    XmlPullParser.END_TAG -> when (p.name) {
                        "channel" -> canalDoXml = null
                        "programme" -> {
                            atualCanal?.let { c ->
                                programas.getOrPut(c) { ArrayList() } +=
                                    ProgramaIptv(atualInicio, atualFim, titulo, descricao.ifEmpty { null })
                            }
                            atualCanal = null
                        }
                    }
                }
                evento = p.next()
            }
        } catch (e: Exception) {
            // XML cortado no fim ainda serve: o que foi lido até ali vale.
            if (programas.isEmpty()) throw e
        }
        return GuiaIptv(programas.mapValues { (_, l) -> l.sortedBy { it.inicio } }, porNome)
    }

    /**
     * `20261214183000 +0900`. Feito à mão: são centenas de milhares de datas,
     * e o SimpleDateFormat levaria segundos.
     */
    fun data(texto: String): Long? {
        fun n(de: Int, ate: Int): Int? {
            if (ate > texto.length) return null
            var v = 0
            for (i in de until ate) {
                val d = texto[i] - '0'
                if (d !in 0..9) return null
                v = v * 10 + d
            }
            return v
        }
        val ano = n(0, 4) ?: return null
        val mes = n(4, 6) ?: return null
        val dia = n(6, 8) ?: return null
        val hora = n(8, 10) ?: return null
        val minuto = n(10, 12) ?: return null
        val segundo = n(12, 14) ?: 0
        var fuso = 0
        val sinal = texto.indexOfFirst { it == '+' || it == '-' }
        if (sinal >= 12) {
            val hh = n(sinal + 1, sinal + 3)
            val mm = n(sinal + 3, sinal + 5)
            if (hh != null && mm != null) fuso = (hh * 3600 + mm * 60) * (if (texto[sinal] == '-') -1 else 1)
        }
        // Dias desde 1970 (algoritmo "days from civil", de Howard Hinnant).
        val y = if (mes <= 2) ano - 1 else ano
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (mes + (if (mes > 2) -3 else 9)) + 2) / 5 + dia - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val dias = era.toLong() * 146097 + doe - 719468
        val segundos = dias * 86400 + hora * 3600 + minuto * 60 + segundo - fuso
        return segundos * 1000
    }
}
