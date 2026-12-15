package com.mauricio.libertyx.iptv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarViewWeek
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.mauricio.libertyx.R
import com.mauricio.libertyx.core.Device
import com.mauricio.libertyx.core.LabTheme
import com.mauricio.libertyx.core.MediaItem
import com.mauricio.libertyx.core.MediaOrigin
import com.mauricio.libertyx.core.Prefs
import com.mauricio.libertyx.core.resumeKey
import com.mauricio.libertyx.library.FundoDeCapa
import com.mauricio.libertyx.library.MenuDoItem
import com.mauricio.libertyx.library.OpcaoDoMenu
import com.mauricio.libertyx.library.margensSobADock
import com.mauricio.libertyx.player.Playback
import com.mauricio.libertyx.rede.ContaDeRede
import com.mauricio.libertyx.rede.ContasDeRede
import com.mauricio.libertyx.tv.cliqueComOpcoes
import com.mauricio.libertyx.tv.cliqueDoCartao
import com.mauricio.libertyx.tv.realceDoFoco
import com.mauricio.libertyx.tv.recebeFoco
import com.mauricio.libertyx.tv.rememberFocoDoCartao
import com.mauricio.libertyx.tv.setasTrocamDeCampo
import com.mauricio.libertyx.tv.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap

// MARK: - Cadastro

/** Um .m3u escolhido no aparelho, ainda não guardado. */
private class ArquivoM3U(val nome: String, val dados: ByteArray) {
    val apelido: String get() = nome.substringBeforeLast('.')
}

/**
 * Conta IPTV: Xtream Codes (servidor, usuário, senha e endereços reserva) ou
 * uma lista M3U (endereço ou arquivo). Salvar já lê a lista — é o teste, e a
 * conta abre na hora.
 */
@Composable
fun EditorDeIptv(conta: ContaDeRede?, onCancel: () -> Unit, onSalvo: () -> Unit) {
    val contexto = LocalContext.current
    val loja = remember { ContasDeRede.get(contexto) }
    val escopo = rememberCoroutineScope()
    val segredoAtual = remember(conta?.id) { conta?.let { loja.segredo(it) }.orEmpty() }

    var xtream by remember { mutableStateOf(conta == null || conta.usuario.isNotEmpty()) }
    var nome by remember { mutableStateOf(conta?.nome.orEmpty()) }
    var servidor by remember { mutableStateOf(if (conta != null && conta.usuario.isNotEmpty()) conta.endereco else "") }
    var usuario by remember { mutableStateOf(conta?.usuario.orEmpty()) }
    var senha by remember { mutableStateOf("") }
    var mostrarSenha by remember { mutableStateOf(false) }
    val reservas = remember { mutableStateListOf<String>().apply { conta?.reservas?.let(::addAll) } }
    var enderecoDaLista by remember {
        mutableStateOf(
            if (conta != null && conta.usuario.isEmpty() && !segredoAtual.startsWith(FonteIptv.PREFIXO_DE_ARQUIVO)) segredoAtual else ""
        )
    }
    var arquivo by remember { mutableStateOf<ArquivoM3U?>(null) }
    var arquivoGuardado by remember {
        mutableStateOf(if (conta != null && segredoAtual.startsWith(FonteIptv.PREFIXO_DE_ARQUIVO)) conta.endereco else null)
    }
    var guia by remember { mutableStateOf(conta?.guia.orEmpty()) }
    var formato by remember { mutableStateOf(conta?.formato ?: "ts") }
    var agente by remember { mutableStateOf(conta?.agente.orEmpty()) }
    var testando by remember { mutableStateOf(false) }
    var falha by remember { mutableStateOf<String?>(null) }

    val escolher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        escopo.launch {
            val lido = withContext(Dispatchers.IO) { lerArquivo(contexto, uri) }
            if (lido != null) {
                arquivo = lido
                falha = null
                if (nome.isBlank()) nome = lido.apelido
            } else {
                falha = contexto.getString(R.string.iptv_arquivo_falhou)
            }
        }
    }

    val valido = if (xtream) servidor.isNotBlank() && usuario.isNotBlank() && (senha.isNotEmpty() || conta != null)
    else arquivo != null || arquivoGuardado != null || enderecoDaLista.isNotBlank()

    fun salvar() {
        testando = true
        falha = null
        escopo.launch {
            try {
                var nova = conta ?: ContaDeRede(tipo = ContaDeRede.Tipo.IPTV, nome = "", endereco = "")
                var doXtream: Triple<String, String, String>? = null
                if (xtream) {
                    doXtream = Triple(servidor, usuario.trim(), senha.ifEmpty { if (conta?.usuario?.isNotEmpty() == true) segredoAtual else "" })
                } else if (arquivo == null && arquivoGuardado == null) {
                    doXtream = XtreamApi.daLista(enderecoDaLista)
                }

                val segredo: String
                val novoArquivo = arquivo
                if (!xtream && novoArquivo != null) {
                    // O arquivo vai para dentro do app: o original pode sumir
                    // dos Downloads, e a conta continua abrindo.
                    nova = nova.copy(endereco = novoArquivo.nome, usuario = "", reservas = emptyList())
                    segredo = FonteIptv.PREFIXO_DE_ARQUIVO + "${nova.id}.m3u"
                } else if (!xtream && arquivoGuardado != null && segredoAtual.isNotEmpty()) {
                    segredo = segredoAtual
                } else if (doXtream != null) {
                    val principal = XtreamApi.normalizar(doXtream.first)
                    nova = nova.copy(
                        endereco = principal, usuario = doXtream.second,
                        reservas = reservas.map(XtreamApi::normalizar).filter { it.isNotEmpty() && it != principal }.distinct(),
                    )
                    segredo = doXtream.third
                } else {
                    val texto = enderecoDaLista.trim()
                    val u = Uri.parse(texto)
                    if (u.host.isNullOrEmpty() || u.scheme?.startsWith("http") != true) {
                        falha = contexto.getString(R.string.iptv_endereco_invalido)
                        return@launch
                    }
                    // Só o servidor fica à vista; o endereço inteiro, que
                    // costuma levar usuário e senha, vai para o cofre.
                    nova = nova.copy(endereco = "${u.scheme}://${u.host}", usuario = "", reservas = emptyList())
                    segredo = texto
                }
                nova = nova.copy(
                    guia = guia.trim().ifEmpty { null },
                    formato = formato.takeIf { it != "ts" },
                    agente = agente.trim().ifEmpty { null },
                )
                nova = nova.copy(nome = nome.trim().ifEmpty { nova.enderecoCurto })

                // Só apelido, guia, formato ou User-Agent mudaram: salva sem
                // ir ao provedor. Ler a lista inteira de novo a cada ajuste
                // falhava quando o provedor estava segurando a conta.
                if (conta != null && novoArquivo == null && conta.endereco == nova.endereco &&
                    conta.usuario == nova.usuario && conta.reservas == nova.reservas && segredoAtual == segredo
                ) {
                    loja.salvar(nova, null)
                    if (conta.guia != nova.guia) Iptv.escopo.launch { Iptv.atualizarGuia(contexto, nova, forcar = true) }
                    onSalvo()
                    return@launch
                }

                val lida = if (!xtream && novoArquivo != null) {
                    withContext(Dispatchers.IO) {
                        val l = novoArquivo.dados.inputStream().bufferedReader().use { LeitorM3U.ler(it) }
                        Iptv.arquivoDaLista(contexto, segredo).writeBytes(novoArquivo.dados)
                        l
                    }
                } else {
                    Iptv.ler(contexto, nova, segredo)
                }
                loja.salvar(nova, segredo)
                Iptv.guardar(contexto, nova, lida)
                Iptv.escopo.launch { Iptv.atualizarGuia(contexto, nova, forcar = true) }
                onSalvo()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                falha = e.message ?: e.javaClass.simpleName
            } finally {
                testando = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!testando) onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.widthIn(max = 560.dp).padding(horizontal = 24.dp),
        containerColor = LabTheme.surface,
        title = { Text(stringResource(if (conta == null) R.string.iptv_nova_conta else R.string.iptv_editar_conta)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).setasTrocamDeCampo()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ficha("Xtream Codes", xtream, Modifier.weight(1f)) { xtream = true }
                    Ficha(stringResource(R.string.iptv_lista_m3u), !xtream, Modifier.weight(1f)) { xtream = false }
                }
                Spacer(Modifier.height(8.dp))
                Campo(nome, { nome = it }, stringResource(R.string.nome))
                if (xtream) {
                    Campo(servidor, { servidor = it }, stringResource(R.string.iptv_servidor), "http://exemplo.com:80", url = true)
                    Campo(usuario, { usuario = it }, stringResource(R.string.usuario))
                    OutlinedTextField(
                        value = senha, onValueChange = { senha = it },
                        label = { Text(stringResource(if (conta != null) R.string.iptv_senha_manter else R.string.senha)) },
                        singleLine = true,
                        visualTransformation = if (mostrarSenha) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (mostrarSenha) KeyboardType.Text else KeyboardType.Password,
                            imeAction = ImeAction.Next,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = mostrarSenha, onCheckedChange = { mostrarSenha = it })
                        Text(stringResource(R.string.mostrar_senha), color = LabTheme.text, fontSize = 13.sp)
                    }
                    Titulo(stringResource(R.string.iptv_reservas))
                    reservas.forEachIndexed { i, r ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) {
                                Campo(r, { reservas[i] = it }, stringResource(R.string.iptv_reserva_n, i + 1), "http://outro.exemplo.com:80", url = true)
                            }
                            IconButton(onClick = { reservas.removeAt(i) }) {
                                Icon(Icons.Filled.Close, stringResource(R.string.remover), tint = LabTheme.muted)
                            }
                        }
                    }
                    TextButton(onClick = { reservas.add("") }) {
                        Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.iptv_reserva_adicionar))
                    }
                    Explica(stringResource(R.string.iptv_reservas_explica))
                } else {
                    val nomeDoArquivo = arquivo?.nome ?: arquivoGuardado
                    if (nomeDoArquivo != null) {
                        Titulo(stringResource(R.string.iptv_arquivo_da_lista))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Description, null, tint = LabTheme.accent, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(nomeDoArquivo, color = LabTheme.text, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            IconButton(onClick = { arquivo = null; arquivoGuardado = null }) {
                                Icon(Icons.Filled.Close, stringResource(R.string.remover), tint = LabTheme.muted)
                            }
                        }
                        TextButton(onClick = { abrirSeletor(contexto, escolher) { falha = it } }) { Text(stringResource(R.string.iptv_trocar_arquivo)) }
                    } else {
                        Campo(enderecoDaLista, { enderecoDaLista = it }, stringResource(R.string.iptv_endereco_lista), "http://exemplo.com/lista.m3u", url = true)
                        TextButton(onClick = { abrirSeletor(contexto, escolher) { falha = it } }) { Text(stringResource(R.string.iptv_escolher_arquivo)) }
                        Explica(stringResource(R.string.iptv_lista_explica))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Campo(guia, { guia = it }, stringResource(R.string.iptv_guia_campo), url = true)
                Explica(stringResource(R.string.iptv_guia_explica))

                Titulo(stringResource(R.string.iptv_avancado))
                if (xtream) {
                    Text(stringResource(R.string.iptv_formato), color = LabTheme.muted, fontSize = 13.sp)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = formato == "ts", onClick = { formato = "ts" })
                        Text(stringResource(R.string.iptv_formato_ts), color = LabTheme.text, fontSize = 14.sp, modifier = Modifier.clickable { formato = "ts" })
                        Spacer(Modifier.width(12.dp))
                        RadioButton(selected = formato == "m3u8", onClick = { formato = "m3u8" })
                        Text("HLS (m3u8)", color = LabTheme.text, fontSize = 14.sp, modifier = Modifier.clickable { formato = "m3u8" })
                    }
                }
                Campo(agente, { agente = it }, stringResource(R.string.iptv_agente))
                Explica(stringResource(R.string.iptv_avancado_explica))

                falha?.let {
                    Text(it, color = Color(0xFFFFA94D), fontSize = 13.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
                Explica(stringResource(R.string.iptv_aviso_legal))
            }
        },
        confirmButton = {
            if (testando) {
                CircularProgressIndicator(Modifier.size(22.dp).padding(end = 8.dp), strokeWidth = 2.dp)
            } else {
                TextButton(enabled = valido, onClick = ::salvar) { Text(stringResource(R.string.salvar)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !testando, onClick = onCancel) { Text(stringResource(R.string.cancelar)) }
        },
    )
}

private fun abrirSeletor(
    contexto: Context,
    escolher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
    falhou: (String) -> Unit,
) {
    // Lista baixada pelo navegador chega com tipos variados (texto, mpegurl,
    // nenhum): o seletor mostra tudo e quem decide é a leitura.
    try {
        escolher.launch(arrayOf("*/*"))
    } catch (e: android.content.ActivityNotFoundException) {
        // Muita TV não tem o seletor de arquivos do Android.
        falhou(contexto.getString(R.string.iptv_sem_seletor))
    }
}

/** Lê um .m3u escolhido. Lista acima de 200 MB não é lista. */
private fun lerArquivo(contexto: Context, uri: Uri): ArquivoM3U? = runCatching {
    var nome = uri.lastPathSegment?.substringAfterLast('/') ?: "lista.m3u"
    contexto.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.let { nome = it }
    }
    val dados = contexto.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    if (dados.isEmpty() || dados.size > 200_000_000) return null
    ArquivoM3U(nome, dados)
}.getOrNull()

@Composable
private fun Campo(valor: String, mudar: (String) -> Unit, rotulo: String, exemplo: String? = null, url: Boolean = false) {
    OutlinedTextField(
        value = valor, onValueChange = mudar,
        label = { Text(rotulo) },
        placeholder = exemplo?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (url) KeyboardType.Uri else KeyboardType.Text, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
    )
}

@Composable
private fun Titulo(texto: String) {
    Text(texto, color = LabTheme.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
}

@Composable
private fun Explica(texto: String) {
    Text(texto, color = LabTheme.faint, fontSize = 11.5.sp, modifier = Modifier.padding(vertical = 4.dp))
}

/** Uma pílula de escolha: grupos, partes, modo do cadastro. */
@Composable
private fun Ficha(texto: String, escolhida: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val forma = RoundedCornerShape(50)
    Box(
        modifier
            .tvFocus(18.dp, scale = 1.04f)
            .clip(forma)
            .background(if (escolhida) LabTheme.accent else LabTheme.glass)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            texto, color = if (escolhida) Color.Black else LabTheme.text,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

// MARK: - Imagens

/** Logotipos e capas do provedor: centenas numa lista, guardados já reduzidos. */
private object ImagensIptv {
    val cache = object : LruCache<String, Bitmap>(28 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    val falharam: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val limite = Semaphore(6)

    suspend fun baixar(url: String): Bitmap? = limite.withPermit {
        withContext(Dispatchers.IO) {
            val bytes = runCatching {
                Iptv.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                    if (r.isSuccessful) r.body?.bytes() else null
                }
            }.getOrNull() ?: return@withContext null
            reduzir(bytes, 400)
        }
    }

    private fun reduzir(bytes: ByteArray, lado: Int): Bitmap? {
        val medidas = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, medidas)
        var amostra = 1
        while (medidas.outWidth / (amostra * 2) >= lado || medidas.outHeight / (amostra * 2) >= lado) amostra *= 2
        return runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = amostra })
        }.getOrNull()
    }
}

@Composable
private fun ImagemRemota(url: String?, modifier: Modifier, preencher: Boolean = false, reserva: String = "", linhas: Int = 2) {
    val imagem by produceState(url?.let { ImagensIptv.cache.get(it) }, url) {
        if (value != null || url.isNullOrBlank() || url in ImagensIptv.falharam) return@produceState
        val b = ImagensIptv.baixar(url)
        if (b != null) {
            ImagensIptv.cache.put(url, b)
            value = b
        } else {
            ImagensIptv.falharam += url
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = imagem
        if (b != null) {
            Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = if (preencher) ContentScale.Crop else ContentScale.Fit)
        } else if (reserva.isNotEmpty()) {
            Text(
                reserva, color = LabTheme.faint, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold,
                maxLines = linhas, textAlign = TextAlign.Center, overflow = TextOverflow.Clip, softWrap = linhas > 1,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/** O logotipo do canal no cartão escuro, como na TV ao vivo do Jellyfin. */
@Composable
private fun LogoDoCanal(canal: CanalIptv, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(8.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF232228), Color(0xFF16161A)))),
    ) {
        ImagemRemota(canal.logo, Modifier.fillMaxSize().padding(4.dp), reserva = canal.nome.take(4), linhas = 1)
    }
}

// MARK: - A conta

private enum class Parte { AO_VIVO, FILMES, SERIES }

private const val FAVORITOS = "★"

/** O começo de uma conta IPTV: TV ao vivo (lista ou guia), filmes e séries. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IptvScreen(conta: ContaDeRede, onBack: () -> Unit) {
    val contexto = LocalContext.current
    val naTv = remember { Device.isTv(contexto) }
    val prefs = remember { Prefs.get(contexto) }
    val escopo = rememberCoroutineScope()

    var parte by remember { mutableStateOf(Parte.AO_VIVO) }
    // null é "Todos"; FAVORITOS é a estrela.
    var grupo by remember { mutableStateOf<String?>(null) }
    var busca by remember { mutableStateOf("") }
    var buscando by remember { mutableStateOf(false) }
    var emGrade by remember { mutableStateOf(prefs.getBoolean("iptv.grade", false)) }
    var lendo by remember { mutableStateOf(false) }
    var falha by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var opcoesDe by remember { mutableStateOf<CanalIptv?>(null) }
    var serie by remember { mutableStateOf<ObraIptv?>(null) }

    val lista = Iptv.listas[conta.id]
    val favoritos = Iptv.favoritos[conta.id].orEmpty()
    val lendoGuia = conta.id in Iptv.lendoGuia.value
    val agora by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    suspend fun atualizar(forcar: Boolean) {
        lendo = true
        try {
            Iptv.atualizar(contexto, conta, forcar)
            falha = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            falha = e.message ?: e.javaClass.simpleName
        } finally {
            lendo = false
        }
    }

    LaunchedEffect(conta.id) {
        Iptv.preparar(contexto, conta)
        grupo = prefs.getString("iptv.grupo.${conta.id}", null)
            ?.takeIf { it == FAVORITOS || Iptv.listas[conta.id]?.gruposDeCanais?.contains(it) == true }
        atualizar(forcar = false)
        Iptv.atualizarGuia(contexto, conta)
    }

    BackHandler {
        when {
            serie != null -> serie = null
            buscando -> { buscando = false; busca = "" }
            else -> onBack()
        }
    }

    fun escolherGrupo(g: String?) {
        grupo = g
        if (parte == Parte.AO_VIVO) prefs.edit().putString("iptv.grupo.${conta.id}", g).apply()
    }

    fun casa(nome: String) = busca.isBlank() || nome.contains(busca.trim(), ignoreCase = true)

    val canais: List<CanalIptv> = remember(lista, grupo, busca, favoritos) {
        val l = lista ?: return@remember emptyList()
        val base = when (val g = grupo) {
            FAVORITOS -> favoritos.mapNotNull { l.canalPorId[it] }
            null -> l.canais
            else -> l.canais.filter { it.grupo == g }
        }
        if (busca.isBlank()) base else base.filter { casa(it.nome) }
    }

    fun tocar(canal: CanalIptv, em: List<CanalIptv>) {
        val itens = em.map { c -> itemDe(conta, c.id, c.nome) }
        val i = em.indexOfFirst { it.id == canal.id }.coerceAtLeast(0)
        Playback.start(contexto, itens[i], itens)
    }

    fun tocar(obra: ObraIptv) {
        val item = itemDe(conta, obra.id, obra.nome)
        Playback.start(contexto, item, listOf(item))
    }

    Box(Modifier.fillMaxSize()) {
        FundoDeCapa(null)
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = margensSobADock(),
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(serie?.nome ?: conta.nome, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (serie != null) Text(conta.nome, color = LabTheme.faint, fontSize = 11.sp, maxLines = 1)
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { if (serie != null) serie = null else onBack() }) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = stringResource(R.string.voltar))
                        }
                    },
                    actions = {
                        if (serie == null && lista != null) {
                            IconButton(onClick = { buscando = !buscando; if (!buscando) busca = "" }) {
                                Icon(Icons.Filled.Search, stringResource(R.string.aba_procurar), tint = if (buscando) LabTheme.accent else LabTheme.muted)
                            }
                            if (parte == Parte.AO_VIVO) {
                                IconButton(onClick = {
                                    emGrade = !emGrade
                                    prefs.edit().putBoolean("iptv.grade", emGrade).apply()
                                }) {
                                    Icon(
                                        if (emGrade) Icons.Filled.ViewList else Icons.Filled.CalendarViewWeek,
                                        stringResource(if (emGrade) R.string.iptv_ver_lista else R.string.iptv_ver_guia),
                                    )
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                if (lendo || lendoGuia) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else Icon(Icons.Filled.MoreVert, stringResource(R.string.iptv_opcoes))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = LabTheme.surface) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.iptv_atualizar_lista)) },
                                    onClick = { menu = false; escopo.launch { atualizar(forcar = true) } },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.iptv_atualizar_guia)) },
                                    onClick = { menu = false; Iptv.escopo.launch { Iptv.atualizarGuia(contexto, conta, forcar = true) } },
                                )
                                lista?.vence?.let { vence ->
                                    val data = android.text.format.DateFormat.getMediumDateFormat(contexto).format(java.util.Date(vence))
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.iptv_assinatura_ate, data), color = LabTheme.muted) },
                                        onClick = { menu = false }, enabled = false,
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        titleContentColor = LabTheme.text,
                        actionIconContentColor = LabTheme.muted,
                        navigationIconContentColor = LabTheme.muted,
                    ),
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                val aberta = serie
                if (aberta != null) {
                    SerieIptv(conta, aberta)
                    return@Column
                }
                if (lista == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        val erro = falha
                        if (erro != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                                Text(stringResource(R.string.iptv_nao_conectou), color = LabTheme.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(6.dp))
                                Text(erro, color = LabTheme.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
                                TextButton(onClick = { escopo.launch { atualizar(forcar = true) } }, modifier = Modifier.tvFocus()) {
                                    Text(stringResource(R.string.iptv_tentar_de_novo))
                                }
                            }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(10.dp))
                                Text(stringResource(R.string.iptv_lendo_lista), color = LabTheme.muted, fontSize = 13.sp)
                            }
                        }
                    }
                    return@Column
                }

                if (buscando) {
                    OutlinedTextField(
                        value = busca, onValueChange = { busca = it },
                        placeholder = { Text(stringResource(R.string.aba_procurar)) },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                if (lista.filmes.isNotEmpty() || lista.series.isNotEmpty()) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Ficha(stringResource(R.string.iptv_ao_vivo), parte == Parte.AO_VIVO) { parte = Parte.AO_VIVO; grupo = null }
                        if (lista.filmes.isNotEmpty()) Ficha(stringResource(R.string.iptv_filmes), parte == Parte.FILMES) { parte = Parte.FILMES; grupo = null }
                        if (lista.series.isNotEmpty()) Ficha(stringResource(R.string.iptv_series), parte == Parte.SERIES) { parte = Parte.SERIES; grupo = null }
                    }
                }
                val grupos = when (parte) {
                    Parte.AO_VIVO -> lista.gruposDeCanais
                    Parte.FILMES -> lista.gruposDeFilmes
                    Parte.SERIES -> lista.gruposDeSeries
                }.filter { it.isNotEmpty() }
                val estadoDosGrupos = rememberLazyListState()
                LaunchedEffect(parte) {
                    val i = grupos.indexOf(grupo)
                    if (i >= 0) estadoDosGrupos.scrollToItem((i + 2).coerceAtLeast(0))
                }
                LazyRow(
                    state = estadoDosGrupos,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (parte == Parte.AO_VIVO) {
                        item { Ficha("$FAVORITOS " + stringResource(R.string.iptv_favoritos), grupo == FAVORITOS) { escolherGrupo(FAVORITOS) } }
                    }
                    item { Ficha(stringResource(R.string.iptv_todos), grupo == null) { escolherGrupo(null) } }
                    items(grupos) { g -> Ficha(g, grupo == g) { escolherGrupo(g) } }
                }

                when (parte) {
                    Parte.AO_VIVO -> when {
                        canais.isEmpty() -> Vazio(
                            if (grupo == FAVORITOS && busca.isBlank()) stringResource(R.string.iptv_nenhum_favorito) else stringResource(R.string.iptv_nada_encontrado),
                            if (grupo == FAVORITOS && busca.isBlank()) stringResource(if (naTv) R.string.iptv_favoritos_explica_tv else R.string.iptv_favoritos_explica) else null,
                        )
                        emGrade && busca.isBlank() -> GradeEpg(conta, canais.take(400), agora) { tocar(it, canais) }
                        else -> LazyColumn(
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(canais, key = { it.id }) { canal ->
                                LinhaDeCanal(
                                    conta, canal, agora,
                                    favorito = canal.id in favoritos,
                                    modifier = Modifier
                                        .tvFocus(12.dp, scale = 1.02f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .cliqueComOpcoes(onClick = { tocar(canal, canais) }, onOpcoes = { opcoesDe = canal }),
                                )
                            }
                        }
                    }
                    Parte.FILMES -> GradeDeObras(lista.filmes.filter { (grupo == null || it.grupo == grupo) && casa(it.nome) }) { tocar(it) }
                    Parte.SERIES -> GradeDeObras(lista.series.filter { (grupo == null || it.grupo == grupo) && casa(it.nome) }) { serie = it }
                }
            }
        }
    }

    opcoesDe?.let { canal ->
        val favorito = canal.id in favoritos
        MenuDoItem(canal.nome, { opcoesDe = null }) {
            OpcaoDoMenu(
                stringResource(if (favorito) R.string.iptv_desfavoritar else R.string.iptv_favoritar),
                icone = Icons.Filled.Star, primeira = true,
            ) {
                Iptv.alternarFavorito(contexto, conta, canal.id)
                opcoesDe = null
            }
        }
    }
}

/** O item que o player recebe: o id da lista, sem endereço (ele leva usuário e senha). */
private fun itemDe(conta: ContaDeRede, id: String, nome: String, duracao: Double? = null): MediaItem {
    val origem = MediaOrigin.Iptv(conta.id, id)
    return MediaItem(id = origem.resumeKey, title = nome, origin = origem, duration = duracao)
}

@Composable
private fun Vazio(titulo: String, explica: String?) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(titulo, color = LabTheme.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (explica != null) {
                Spacer(Modifier.height(6.dp))
                Text(explica, color = LabTheme.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
        }
    }
}

/** Uma linha da lista de canais: logotipo, número e nome, o que passa agora. */
@Composable
private fun LinhaDeCanal(conta: ContaDeRede, canal: CanalIptv, agora: Long, favorito: Boolean, modifier: Modifier) {
    val contexto = LocalContext.current
    val programa = Iptv.agora(conta, canal, agora)
    Row(modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        LogoDoCanal(canal, Modifier.width(72.dp).height(44.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (favorito) {
                    Icon(Icons.Filled.Star, null, tint = LabTheme.accent, modifier = Modifier.size(12.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    listOfNotNull(canal.numero?.toString(), canal.nome).joinToString(" · "),
                    color = LabTheme.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (programa != null) {
                Text(programa.titulo, color = LabTheme.muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(programa.horario(contexto), color = LabTheme.faint, fontSize = 11.sp)
                    Spacer(Modifier.width(8.dp))
                    LinearProgressIndicator(
                        progress = { programa.andamento(agora) },
                        modifier = Modifier.width(90.dp).height(3.dp).clip(RoundedCornerShape(2.dp)),
                        color = LabTheme.accent, trackColor = Color.White.copy(alpha = 0.12f),
                    )
                }
            }
        }
    }
}

// MARK: - O guia em grade

/**
 * O guia: uma linha por canal, os programas como blocos na linha do tempo, um
 * traço dourado no agora. Arrastar para o lado anda no tempo (no controle da
 * TV, as setas); tocar num canal abre ele.
 */
@Composable
private fun GradeEpg(conta: ContaDeRede, canais: List<CanalIptv>, agora: Long, onTocar: (CanalIptv) -> Unit) {
    val contexto = LocalContext.current
    val meiaHora = 30 * 60_000L
    val inicio = remember { (System.currentTimeMillis() - meiaHora).let { it - it % meiaHora } }
    val totalMin = 30 * 60f
    val dpPorMin = 4.dp
    val pxPorMin = with(LocalDensity.current) { dpPorMin.toPx() }
    var deslocMin by remember { mutableFloatStateOf(0f) }
    val colunaDoCanal = 116.dp
    val formatoDaHora = remember { android.text.format.DateFormat.getTimeFormat(contexto) }

    fun andar(min: Float) {
        deslocMin = (deslocMin + min).coerceIn(0f, totalMin - 60f)
    }

    Column(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectHorizontalDragGestures { _, dx -> andar(-dx / pxPorMin) }
        },
    ) {
        // As horas, de meia em meia.
        Row(Modifier.fillMaxWidth().height(26.dp)) {
            Spacer(Modifier.width(colunaDoCanal))
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
                val largura = maxWidth
                var t = inicio
                while (t < inicio + (totalMin * 60_000).toLong()) {
                    val x = minutosAte(inicio, t, deslocMin, dpPorMin)
                    if (x > -80.dp && x < largura) {
                        Text(
                            formatoDaHora.format(java.util.Date(t)), color = LabTheme.muted, fontSize = 11.sp,
                            modifier = Modifier.offset(x = x + 4.dp).align(Alignment.CenterStart),
                        )
                    }
                    t += meiaHora
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
            items(canais, key = { it.id }) { canal ->
                val programas = Iptv.programas(conta, canal)
                Row(
                    Modifier.fillMaxWidth().height(60.dp).padding(vertical = 2.dp)
                        .onPreviewKeyEvent { e ->
                            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (e.key) {
                                Key.DirectionRight -> { andar(30f); true }
                                Key.DirectionLeft -> if (deslocMin > 0f) { andar(-30f); true } else false
                                else -> false
                            }
                        }
                        .tvFocus(10.dp, scale = 1.01f)
                        .clip(RoundedCornerShape(10.dp))
                        .cliqueDoCartao { onTocar(canal) },
                ) {
                    Row(Modifier.width(colunaDoCanal).fillMaxHeight().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        LogoDoCanal(canal, Modifier.width(48.dp).height(36.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(canal.nome, color = LabTheme.text, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
                        val largura = maxWidth
                        if (programas.isEmpty()) {
                            Box(
                                Modifier.fillMaxSize().padding(1.dp).clip(RoundedCornerShape(6.dp)).background(LabTheme.glass),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(stringResource(R.string.iptv_sem_guia), color = LabTheme.faint, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp))
                            }
                        }
                        for (p in programas) {
                            val x = minutosAte(inicio, p.inicio, deslocMin, dpPorMin)
                            val w = dpPorMin * ((p.fim - p.inicio) / 60_000f)
                            if (x + w < 0.dp || x > largura) continue
                            val noAr = p.inicio <= agora && p.fim > agora
                            Box(
                                Modifier.offset(x = x).width(w).fillMaxHeight().padding(1.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (noAr) LabTheme.accent.copy(alpha = 0.22f) else LabTheme.glass)
                                    .border(0.5.dp, LabTheme.glassBorder, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                            ) {
                                Column {
                                    Text(p.titulo, color = LabTheme.text, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(p.horario(contexto), color = LabTheme.faint, fontSize = 10.sp, maxLines = 1)
                                }
                            }
                        }
                        // O agora.
                        val xAgora = minutosAte(inicio, agora, deslocMin, dpPorMin)
                        if (xAgora >= 0.dp && xAgora < largura) {
                            Box(Modifier.offset(x = xAgora).width(2.dp).fillMaxHeight().background(LabTheme.accent))
                        }
                    }
                }
            }
        }
    }
}

private fun minutosAte(inicio: Long, t: Long, deslocMin: Float, dpPorMin: Dp): Dp =
    dpPorMin * ((t - inicio) / 60_000f - deslocMin)

// MARK: - Filmes e séries

@Composable
private fun GradeDeObras(obras: List<ObraIptv>, aoTocar: (ObraIptv) -> Unit) {
    val naTv = Device.isTv(LocalContext.current)
    if (obras.isEmpty()) {
        Vazio(stringResource(R.string.iptv_nada_encontrado), null)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (naTv) 130.dp else 104.dp),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        items(obras, key = { it.id }) { obra ->
            val foco = rememberFocoDoCartao()
            Column(Modifier.recebeFoco(foco).cliqueDoCartao { aoTocar(obra) }) {
                ImagemRemota(
                    obra.capa,
                    Modifier.fillMaxWidth().aspectRatio(2f / 3f)
                        .realceDoFoco(foco, 10.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1F1F1F))
                        .border(0.5.dp, LabTheme.glassBorder, RoundedCornerShape(10.dp)),
                    preencher = true, reserva = obra.nome,
                )
                Spacer(Modifier.height(6.dp))
                Text(obra.nome, color = LabTheme.text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Os episódios de uma série do Xtream, por temporada. */
@Composable
private fun SerieIptv(conta: ContaDeRede, serie: ObraIptv) {
    val contexto = LocalContext.current
    var episodios by remember { mutableStateOf<List<EpisodioIptv>?>(null) }
    var falha by remember { mutableStateOf<String?>(null) }
    var temporada by remember { mutableStateOf(1) }

    LaunchedEffect(serie.id) {
        try {
            val lidos = Iptv.episodios(contexto, conta, serie.id)
            episodios = lidos
            temporada = lidos.map { it.temporada }.minOrNull() ?: 1
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            falha = e.message ?: e.javaClass.simpleName
        }
    }

    val todos = episodios
    when {
        falha != null -> Vazio(stringResource(R.string.iptv_nao_conectou), falha)
        todos == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        todos.isEmpty() -> Vazio(stringResource(R.string.iptv_nenhum_episodio), null)
        else -> {
            val temporadas = todos.map { it.temporada }.distinct().sorted()
            val daTemporada = todos.filter { it.temporada == temporada }
            Column(Modifier.fillMaxSize()) {
                if (temporadas.size > 1) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(temporadas) { t -> Ficha(stringResource(R.string.iptv_temporada_n, t), t == temporada) { temporada = t } }
                    }
                }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                    itemsIndexed(daTemporada, key = { _, e -> e.id }) { i, e ->
                        Row(
                            Modifier.fillMaxWidth()
                                .tvFocus(12.dp, scale = 1.02f)
                                .clip(RoundedCornerShape(12.dp))
                                .cliqueDoCartao {
                                    val itens = daTemporada.map { ep -> itemDe(conta, ep.id, "${ep.numero}. ${ep.titulo}", ep.duracao) }
                                    Playback.start(contexto, itens[i], itens)
                                }
                                .padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ImagemRemota(
                                e.capa ?: serie.capa,
                                Modifier.width(120.dp).height(68.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1F1F1F)),
                                preencher = true, reserva = e.numero.toString(),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${e.numero}. ${e.titulo}", color = LabTheme.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                e.sinopse?.let {
                                    Text(it, color = LabTheme.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// MARK: - O mini-guia do player

/** Os rótulos da lista de canais por cima do vídeo (ver PlayerActivity.mostrarCanais). */
object CanaisNoPlayer {
    fun rotulos(context: Context, contaId: String, itens: List<MediaItem>): List<String> {
        val conta = ContasDeRede.get(context).byId(contaId)
        val porId = conta?.let { Iptv.listas[it.id]?.canalPorId }.orEmpty()
        val agora = System.currentTimeMillis()
        return itens.map { item ->
            val id = (item.origin as? MediaOrigin.Iptv)?.item
            val canal = id?.let { porId[it] }
            if (canal == null || conta == null) return@map item.title
            val nome = listOfNotNull(canal.numero?.toString(), canal.nome).joinToString(" · ")
            val programa = Iptv.agora(conta, canal, agora)?.titulo
            if (programa != null) "$nome — $programa" else nome
        }
    }
}
