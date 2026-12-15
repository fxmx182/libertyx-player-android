package com.mauricio.libertyx.library

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mauricio.libertyx.R
import com.mauricio.libertyx.core.LabTheme
import com.mauricio.libertyx.core.LibertyXTheme
import com.mauricio.libertyx.core.RegistroDeErros
import com.mauricio.libertyx.core.labCard
import com.mauricio.libertyx.rede.AlvoDeTeste
import com.mauricio.libertyx.rede.ContaDeRede
import com.mauricio.libertyx.rede.DegrauDeQualidade
import com.mauricio.libertyx.rede.NotaDeVelocidade
import com.mauricio.libertyx.rede.ResultadoDeVelocidade
import com.mauricio.libertyx.rede.TesteDeVelocidade
import com.mauricio.libertyx.tv.tvFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * As duas ferramentas de Ajustes que o iPhone já tinha: o Registro de erros e
 * o Teste de velocidade. Uma tela cada, numa atividade só.
 */
class FerramentasActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val qual = intent.getStringExtra(EXTRA) ?: REGISTRO
        setContent {
            LibertyXTheme {
                Surface(color = LabTheme.background, modifier = Modifier.fillMaxSize()) {
                    if (qual == VELOCIDADE) TelaDeVelocidade(onVoltar = ::finish)
                    else TelaDoRegistro(onVoltar = ::finish)
                }
            }
        }
    }

    companion object {
        private const val EXTRA = "ferramenta"
        private const val REGISTRO = "registro"
        private const val VELOCIDADE = "velocidade"

        fun registro(contexto: Context) = abrir(contexto, REGISTRO)
        fun velocidade(contexto: Context) = abrir(contexto, VELOCIDADE)

        private fun abrir(contexto: Context, qual: String) {
            contexto.startActivity(
                Intent(contexto, FerramentasActivity::class.java).putExtra(EXTRA, qual)
                    .apply { if (contexto !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            )
        }
    }
}

// ─── Registro de erros ──────────────────────────────────────────────────────

/** Quantas linhas a tela mostra; o resto continua no registro e vai na cópia. */
private const val TETO_DE_LINHAS = 3000

/**
 * O que vai para a área de transferência: o fim do registro. Colar meio
 * megabyte numa conversa não ajuda ninguém; o que importa é o que veio logo
 * antes do problema.
 */
private const val TETO_DA_COPIA = 60_000

/**
 * O registro, para copiar e colar na conversa de suporte (ver
 * [RegistroDeErros]). O mais novo fica embaixo, como num chat; a tela já abre
 * lá, que é onde está o que acabou de acontecer.
 */
@Composable
private fun TelaDoRegistro(onVoltar: () -> Unit) {
    val contexto = LocalContext.current
    var texto by remember { mutableStateOf<String?>(null) }
    var versao by remember { mutableStateOf(0) }
    var copiado by remember { mutableStateOf(false) }
    val estado = rememberLazyListState()

    LaunchedEffect(versao) {
        texto = withContext(Dispatchers.IO) {
            val proprio = RegistroDeErros.texto()
            val doSistema = RegistroDeErros.doLogcat()
            if (doSistema.isBlank()) proprio
            else proprio.trimEnd('\n') + "\n\n── " + contexto.getString(R.string.registro_logcat) + " ──\n" + doSistema
        }
    }
    val linhas = remember(texto) {
        texto.orEmpty().split('\n').dropLastWhile { it.isEmpty() }.takeLast(TETO_DE_LINHAS)
    }
    LaunchedEffect(linhas.size) {
        if (linhas.isNotEmpty()) estado.scrollToItem(linhas.size + 1)
    }

    Box(Modifier.fillMaxSize()) {
        FundoDeCapa(null)
        LazyColumn(Modifier.fillMaxSize(), state = estado, contentPadding = margens()) {
            item { BarraDaFerramenta(onVoltar) }
            item {
                Titulo(stringResource(R.string.registro_de_erros), stringResource(R.string.registro_explica))
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BotaoDaFerramenta(
                        if (copiado) stringResource(R.string.copiado) else stringResource(R.string.copiar),
                        Icons.Outlined.ContentCopy, destaque = true, modifier = Modifier.weight(1f),
                    ) {
                        val tudo = texto.orEmpty()
                        if (tudo.isNotEmpty()) {
                            val area = contexto.getSystemService(ClipboardManager::class.java)
                            area?.setPrimaryClip(ClipData.newPlainText("LibertyX", tudo.takeLast(TETO_DA_COPIA)))
                            copiado = true
                        }
                    }
                    BotaoDaFerramenta(stringResource(R.string.limpar), Icons.Outlined.DeleteOutline, modifier = Modifier.weight(1f)) {
                        RegistroDeErros.limpar()
                        copiado = false
                        versao++
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            if (texto != null && linhas.isEmpty()) {
                item { Text(stringResource(R.string.registro_vazio), color = LabTheme.muted, fontSize = 13.sp) }
            }
            // Linha a linha e preguiçoso: o registro chega a 512 KB, e montar
            // tudo num texto só travava a tela no iPhone.
            items(linhas.size) { i ->
                Text(
                    linhas[i], color = LabTheme.text, fontSize = 11.sp, lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().background(LabTheme.glass).padding(horizontal = 12.dp, vertical = 1.dp),
                )
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun BarraDaFerramenta(onVoltar: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
        BotaoRedondo(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.voltar), onVoltar)
    }
}

@Composable
private fun BotaoDaFerramenta(
    texto: String,
    icone: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    destaque: Boolean = false,
    onClick: () -> Unit,
) {
    val forma = RoundedCornerShape(26.dp)
    Row(
        modifier.tvFocus(26.dp, scale = 1.03f).clip(forma)
            .background(
                if (destaque) Brush.horizontalGradient(listOf(LabTheme.accent, LabTheme.orange))
                else Brush.horizontalGradient(listOf(LabTheme.glass, LabTheme.glass))
            )
            .border(0.5.dp, if (destaque) Color.Transparent else LabTheme.glassBorder, forma)
            .clickable(onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val cor = if (destaque) Color.Black else LabTheme.text
        Icon(icone, null, tint = cor, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(9.dp))
        Text(texto, color = cor, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

// ─── Teste de velocidade ────────────────────────────────────────────────────

/**
 * Quanto cada servidor entrega até este aparelho, e o que isso quer dizer em
 * vídeo — "347 Mb/s" sozinho não diz se o remux 4K vai engasgar.
 */
@Composable
private fun TelaDeVelocidade(onVoltar: () -> Unit) {
    val contexto = LocalContext.current
    val alvos = remember { AlvoDeTeste.todos(contexto) }
    var escolhido by remember { mutableStateOf<String?>(null) }
    remember { TesteDeVelocidade.carregar(contexto); 0 }
    // Sair da tela é desistir: o teste ocupa a rede inteira.
    DisposableEffect(Unit) { onDispose { TesteDeVelocidade.cancelar() } }

    val emTeste = TesteDeVelocidade.emTeste.value
    val emFoco = alvos.firstOrNull { it.id == (emTeste ?: escolhido ?: TesteDeVelocidade.ultimo.value) } ?: alvos.firstOrNull()
    val rodando = TesteDeVelocidade.rodando

    Box(Modifier.fillMaxSize()) {
        FundoDeCapa(null)
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = margens(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item { BarraDaFerramenta(onVoltar) }
            item {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                    Titulo(stringResource(R.string.vel_titulo), stringResource(R.string.vel_subtitulo))
                    Spacer(Modifier.height(16.dp))
                }
            }
            if (alvos.isEmpty()) {
                item { VazioDeVelocidade() }
            } else {
                item {
                    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                        emFoco?.let { PainelDeVelocidade(it) }
                        Spacer(Modifier.height(16.dp))
                        BotaoDaFerramenta(
                            when {
                                rodando -> stringResource(R.string.vel_parar)
                                alvos.size == 1 -> stringResource(R.string.vel_testar)
                                else -> stringResource(R.string.vel_testar_todos)
                            },
                            if (rodando) Icons.Filled.Stop else Icons.Filled.Speed,
                            destaque = !rodando, modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (rodando) TesteDeVelocidade.cancelar()
                            else { escolhido = null; TesteDeVelocidade.testar(contexto, alvos) }
                        }
                        Spacer(Modifier.height(22.dp))
                        Secao(stringResource(R.string.servidores), alvos.size.toString())
                    }
                }
                items(alvos, key = { it.id }) { alvo ->
                    Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(bottom = 10.dp)) {
                        CartaoDeServidor(alvo, emFoco = emFoco?.id == alvo.id) {
                            escolhido = alvo.id
                            if (TesteDeVelocidade.emTeste.value != alvo.id) TesteDeVelocidade.testar(contexto, listOf(alvo))
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.vel_rodape), color = LabTheme.faint, fontSize = 11.5.sp,
                        modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 6.dp, bottom = 24.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun VazioDeVelocidade() {
    Column(
        Modifier.widthIn(max = 640.dp).fillMaxWidth().labCard().padding(vertical = 40.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Speed, null, tint = LabTheme.accent, modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(14.dp))
        Text(stringResource(R.string.vel_vazio_titulo), color = LabTheme.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.vel_vazio_texto), color = LabTheme.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

/** A cor do resultado: do vermelho (não dá para vídeo) ao verde. */
private fun corDa(mbps: Double): Color = when {
    mbps >= 60 -> LabTheme.green
    mbps >= 20 -> LabTheme.accent
    mbps >= 8 -> LabTheme.orange
    else -> LabTheme.red
}

private fun formatarMbps(valor: Double): String = when {
    valor >= 100 -> valor.roundToInt().toString()
    valor >= 10 -> String.format(Locale.getDefault(), "%.0f", valor)
    else -> String.format(Locale.getDefault(), "%.1f", valor)
}

private fun formatarMs(valor: Double): String =
    if (valor >= 10) valor.roundToInt().toString() else String.format(Locale.getDefault(), "%.1f", valor)

private fun formatarMegabytes(mb: Double): String =
    if (mb >= 1000) String.format(Locale.getDefault(), "%.1f GB", mb / 1000) else "${mb.roundToInt()} MB"

/** O cartão grande: o velocímetro, a onda da banda, os números e o que dá para tocar. */
@Composable
private fun PainelDeVelocidade(alvo: AlvoDeTeste) {
    val medindo = TesteDeVelocidade.emTeste.value == alvo.id
    val resultado = TesteDeVelocidade.resultados[alvo.id]
    val falha = if (medindo) null else TesteDeVelocidade.falhas[alvo.id]
    val fase = TesteDeVelocidade.fase.value
    val valor = when {
        medindo -> TesteDeVelocidade.agora.doubleValue
        falha == null -> resultado?.mbps ?: 0.0
        else -> 0.0
    }
    val onda = if (medindo) TesteDeVelocidade.amostras.toList() else resultado?.amostras.orEmpty()
    val legenda = when {
        medindo -> when (fase) {
            TesteDeVelocidade.Fase.RESPOSTA -> stringResource(R.string.vel_medindo_resposta)
            TesteDeVelocidade.Fase.PREPARANDO -> stringResource(R.string.vel_procurando)
            else -> stringResource(R.string.vel_lendo_do_servidor)
        }
        falha != null -> stringResource(R.string.vel_nao_deu)
        resultado != null -> stringResource(NotaDeVelocidade.de(resultado.mbps).nomeRes)
        else -> stringResource(R.string.vel_ainda_nao)
    }
    val corDaLegenda = when {
        medindo -> LabTheme.muted
        falha != null -> LabTheme.orange
        resultado == null -> LabTheme.faint
        else -> corDa(resultado.mbps)
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp))
            .background(
                Brush.radialGradient(
                    listOf(LabTheme.accent.copy(alpha = if (medindo) 0.16f else 0.08f), Color.Transparent),
                    center = Offset.Unspecified, radius = 900f,
                )
            )
            .labCard(26.dp)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        CabecalhoDoServidor(alvo, if (medindo) null else resultado)
        Velocimetro(valor, legenda, corDaLegenda, medindo)
        if (onda.size >= 2) Onda(onda, ativa = medindo)
        Numeros(medindo, resultado, falha)
        when {
            falha != null -> Aviso(falha)
            !medindo && resultado != null -> {
                Escada(resultado.mbps)
                if (resultado.tropecos > 0) Aviso(pluralStringResource(R.plurals.vel_quedas, resultado.tropecos, resultado.tropecos))
                Text(
                    stringResource(NotaDeVelocidade.de(resultado.mbps).vereditoRes),
                    color = LabTheme.text.copy(alpha = 0.85f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold,
                )
                resultado.lido?.let { lido ->
                    Text(
                        stringResource(R.string.vel_leu, formatarMegabytes(resultado.megabytes), lido),
                        color = LabTheme.faint, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    )
                }
            }
            medindo -> TesteDeVelocidade.lendo.value?.let { lendo ->
                Text(
                    stringResource(R.string.vel_lendo, lendo),
                    color = LabTheme.faint, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }
    }
}

@Composable
private fun IconeDoServidor(alvo: AlvoDeTeste, tamanho: Int) {
    Box(
        Modifier.size(tamanho.dp).clip(RoundedCornerShape((tamanho / 4).dp)).background(Color.White.copy(alpha = 0.07f)),
        contentAlignment = Alignment.Center,
    ) {
        val conta = alvo.conta
        when {
            alvo.smb != null -> Image(painterResource(R.drawable.logo_smb), null, Modifier.size((tamanho * 0.7f).dp))
            conta?.tipo == ContaDeRede.Tipo.JELLYFIN -> Image(painterResource(R.drawable.logo_jellyfin), null, Modifier.size((tamanho * 0.7f).dp))
            conta?.tipo == ContaDeRede.Tipo.IPTV -> Image(painterResource(R.drawable.logo_iptv), null, Modifier.size((tamanho * 0.7f).dp))
            else -> Icon(Icons.Outlined.Cloud, null, tint = LabTheme.accent, modifier = Modifier.size((tamanho * 0.6f).dp))
        }
    }
}

@Composable
private fun CabecalhoDoServidor(alvo: AlvoDeTeste, resultado: ResultadoDeVelocidade?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconeDoServidor(alvo, 36)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(alvo.nome, color = LabTheme.text, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${alvo.tipo} · ${resultado?.ip ?: alvo.endereco}",
                color = LabTheme.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (resultado != null) {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                resultado.interfaceDeRede?.let { Etiqueta(it) }
                resultado.naRedeDeCasa?.let {
                    Etiqueta(stringResource(if (it) R.string.vel_rede_de_casa else R.string.vel_internet))
                }
            }
        }
    }
}

@Composable
private fun Etiqueta(texto: String) {
    Text(
        texto, color = LabTheme.muted, fontSize = 10.5.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.07f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
private fun Aviso(texto: String) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Filled.Warning, null, tint = LabTheme.orange, modifier = Modifier.size(16.dp).padding(top = 1.dp))
        Spacer(Modifier.width(6.dp))
        Text(texto, color = LabTheme.orange, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * O mostrador: 270° em escala logarítmica, de 1 a 1000 Mb/s. Logarítmica
 * porque a diferença que importa é entre 5 e 50 (assiste ou não assiste), e
 * não entre 500 e 900.
 */
@Composable
private fun Velocimetro(valor: Double, legenda: String, corDaLegenda: Color, ativo: Boolean) {
    val fracao = TesteDeVelocidade.fracao(valor)
    val marcas = listOf(1.0, 5.0, 10.0, 50.0, 100.0, 500.0, 1000.0)
    Box(Modifier.fillMaxWidth().height(230.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(230.dp)) {
            val espessura = 14.dp.toPx()
            val lado = size.minDimension - espessura
            val canto = Offset((size.width - lado) / 2, (size.height - lado) / 2)
            val area = Size(lado, lado)
            drawArc(Color.White.copy(alpha = 0.08f), 135f, 270f, false, canto, area, style = Stroke(espessura, cap = StrokeCap.Round))
            // Os tracinhos de cada décimo da escala.
            val centro = Offset(size.width / 2, size.height / 2)
            val raio = lado / 2
            for (i in 0..30) {
                val principal = i % 10 == 0
                val angulo = Math.toRadians(135.0 + 270.0 * i / 30)
                val de = raio - espessura - (if (principal) 4.dp else 6.dp).toPx()
                val ate = raio - espessura - (if (principal) 13.dp else 11.dp).toPx()
                drawLine(
                    Color.White.copy(alpha = if (principal) 0.35f else 0.13f),
                    Offset(centro.x + de * cos(angulo).toFloat(), centro.y + de * sin(angulo).toFloat()),
                    Offset(centro.x + ate * cos(angulo).toFloat(), centro.y + ate * sin(angulo).toFloat()),
                    strokeWidth = if (principal) 2.dp.toPx() else 1.dp.toPx(),
                )
            }
            if (fracao > 0f) {
                drawArc(
                    Brush.sweepGradient(
                        0f to LabTheme.orange, 0.375f to LabTheme.orange, 0.75f to LabTheme.accent, 1f to Color.White,
                        center = centro,
                    ),
                    135f, 270f * fracao, false, canto, area, style = Stroke(espessura, cap = StrokeCap.Round),
                )
                val ponta = Math.toRadians(135.0 + 270.0 * fracao)
                drawCircle(
                    Color.White, 4.dp.toPx(),
                    Offset(centro.x + raio * cos(ponta).toFloat(), centro.y + raio * sin(ponta).toFloat()),
                )
            }
        }
        // Os números da escala, por dentro do arco.
        Box(Modifier.size(230.dp)) {
            marcas.forEach { marca ->
                val angulo = Math.toRadians(135.0 + 270.0 * TesteDeVelocidade.fracao(marca))
                val r = 115 - 7 - 14 - 26
                Text(
                    if (marca >= 1000) "1G" else marca.toInt().toString(),
                    color = if (valor >= marca && valor > 0) LabTheme.text.copy(alpha = 0.7f) else LabTheme.faint,
                    fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center)
                        .offset(x = (r * cos(angulo)).dp, y = (r * sin(angulo)).dp),
                )
            }
        }
        Column(Modifier.offset(y = (-8).dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                formatarMbps(valor), color = LabTheme.text, fontSize = 50.sp, fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-1.5).sp, maxLines = 1,
            )
            Text("Mb/s", color = LabTheme.muted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        // A nota entre as duas pontas do arco, abaixo da escala.
        Text(
            legenda.uppercase(), color = corDaLegenda, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.8.sp, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
        )
    }
}

/** A banda a cada instante, como uma onda que preenche por baixo. */
@Composable
private fun Onda(valores: List<Double>, ativa: Boolean) {
    Canvas(Modifier.fillMaxWidth().height(54.dp)) {
        val maximo = (valores.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
        val passo = size.width / (valores.size - 1).coerceAtLeast(1)
        val linha = Path()
        valores.forEachIndexed { i, v ->
            val x = i * passo
            val y = size.height - (v / maximo).toFloat() * size.height * 0.9f
            if (i == 0) linha.moveTo(x, y) else linha.lineTo(x, y)
        }
        val preenchido = Path().apply {
            addPath(linha)
            lineTo((valores.size - 1) * passo, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(preenchido, Brush.verticalGradient(listOf(LabTheme.accent.copy(alpha = if (ativa) 0.35f else 0.22f), Color.Transparent)))
        drawPath(linha, LabTheme.accent.copy(alpha = if (ativa) 1f else 0.7f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Resposta, variação e pico: os três números que explicam a banda. */
@Composable
private fun Numeros(medindo: Boolean, resultado: ResultadoDeVelocidade?, falha: String?) {
    val resposta = if (medindo) TesteDeVelocidade.resposta.value else resultado?.resposta
    val variacao = if (medindo) null else resultado?.variacao
    val pico = if (medindo) TesteDeVelocidade.amostras.maxOrNull() else resultado?.pico
    val banda = if (medindo) TesteDeVelocidade.agora.doubleValue else if (falha == null) resultado?.mbps else null
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.22f)).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Numero(stringResource(R.string.vel_resposta), resposta?.let(::formatarMs), "ms")
        Divisoria()
        Numero(stringResource(R.string.vel_variacao), variacao?.let(::formatarMs), "ms")
        Divisoria()
        Numero(stringResource(R.string.vel_pico), pico?.let(::formatarMbps), "Mb/s")
        Divisoria()
        Numero("MB/s", banda?.let { formatarMbps(it / 8) }, null)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Numero(titulo: String, valor: String?, unidade: String?) {
    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(titulo.uppercase(), color = LabTheme.faint, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp, maxLines = 1)
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(valor ?: "—", color = if (valor == null) LabTheme.faint else LabTheme.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (unidade != null && valor != null) {
                Spacer(Modifier.width(2.dp))
                Text(unidade, color = LabTheme.muted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 2.dp))
            }
        }
    }
}

@Composable
private fun Divisoria() {
    Box(Modifier.width(0.5.dp).height(28.dp).background(LabTheme.glassBorder))
}

/** O que dá para tocar: os degraus acesos até onde a banda chega. */
@Composable
private fun Escada(mbps: Double) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DegrauDeQualidade.entries.forEach { degrau ->
            val aceso = mbps >= degrau.minimo
            Text(
                degrau.nome, textAlign = TextAlign.Center, maxLines = 1,
                color = if (aceso) Color.Black else LabTheme.faint, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(9.dp))
                    .background(if (aceso) corDa(mbps) else Color.White.copy(alpha = 0.06f))
                    .padding(vertical = 7.dp),
            )
        }
    }
}

/** Uma linha por servidor: o último resultado, a fila ou a falha. Tocar mede de novo. */
@Composable
private fun CartaoDeServidor(alvo: AlvoDeTeste, emFoco: Boolean, onClick: () -> Unit) {
    val medindo = TesteDeVelocidade.emTeste.value == alvo.id
    val naFila = alvo.id in TesteDeVelocidade.fila
    val resultado = TesteDeVelocidade.resultados[alvo.id]
    val falha = TesteDeVelocidade.falhas[alvo.id]
    val forma = RoundedCornerShape(LabTheme.radiusCard)
    Row(
        Modifier.fillMaxWidth().tvFocus(LabTheme.radiusCard, scale = 1.02f).clip(forma)
            .background(if (emFoco) LabTheme.accent.copy(alpha = 0.08f) else LabTheme.glass)
            .border(if (emFoco) 1.dp else 0.5.dp, if (emFoco) LabTheme.accent.copy(alpha = 0.5f) else LabTheme.glassBorder, forma)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconeDoServidor(alvo, 32)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(alvo.nome, color = LabTheme.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${alvo.tipo} · ${alvo.endereco}", color = LabTheme.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            when {
                medindo -> Text(
                    "${formatarMbps(TesteDeVelocidade.agora.doubleValue)} Mb/s",
                    color = LabTheme.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                )
                naFila -> Text(stringResource(R.string.vel_na_fila), color = LabTheme.muted, fontSize = 13.sp)
                falha != null -> Text(stringResource(R.string.vel_nao_deu), color = LabTheme.orange, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                resultado != null -> {
                    Text("${formatarMbps(resultado.mbps)} Mb/s", color = corDa(resultado.mbps), fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    resultado.resposta?.let { Text("${formatarMs(it)} ms", color = LabTheme.muted, fontSize = 11.5.sp) }
                }
                else -> Text(stringResource(R.string.vel_testar), color = LabTheme.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
