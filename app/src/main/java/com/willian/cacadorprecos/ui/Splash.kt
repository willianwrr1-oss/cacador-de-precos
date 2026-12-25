package com.willian.cacadorprecos.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

private const val DURACAO = 4000f
private val Fundo = Color(0xFF1B1B3A)
private val Laranja = Color(0xFFFF8A5B)

/** Abertura "Na mira": a mira fecha sobre o cifrão e solta pulsos. Dura 4 s; um toque pula. */
@Composable
fun SplashScreen(onFim: () -> Unit) {
    var ms by remember { mutableStateOf(0f) }
    // conta o tempo pelos quadros: vale 4 s mesmo com as animações do aparelho desligadas
    LaunchedEffect(Unit) {
        val inicio = withFrameMillis { it }
        while (ms < DURACAO) {
            ms = withFrameMillis { (it - inicio).toFloat() }
        }
        onFim()
    }

    fun trecho(de: Float, ate: Float) = ((ms - de) / (ate - de)).coerceIn(0f, 1f)
    fun suave(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)

    val mira = suave(trecho(100f, 1600f))
    val nome = suave(trecho(1600f, 2400f))
    val saida = 1f - trecho(3700f, DURACAO)

    Box(
        Modifier.fillMaxSize().background(Fundo).clickable { onFim() },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val centro = Offset(size.width / 2f, size.height * 0.42f)
            val u = size.width / 160f
            // pulsos depois que a mira trava
            for (atraso in listOf(1600f, 2500f, 3200f)) {
                val t = trecho(atraso, atraso + 900f)
                if (t > 0f && t < 1f) {
                    drawCircle(Laranja, radius = (30f + 46f * t) * u, center = centro, alpha = (1f - t) * saida, style = Stroke(2.5f * u))
                }
            }
            drawCircle(Laranja, radius = 26f * u, center = centro, alpha = saida)

            // quatro cantos da mira: chegam girando de -90° e encolhendo
            val escala = 1.7f - 0.7f * mira
            val giro = Math.toRadians((-90.0 * (1f - mira)))
            val c = cos(giro).toFloat()
            val s = sin(giro).toFloat()
            fun ponto(x: Float, y: Float) =
                Offset(centro.x + (x * c - y * s) * escala * u, centro.y + (x * s + y * c) * escala * u)
            for (sx in listOf(-1f, 1f)) {
                for (sy in listOf(-1f, 1f)) {
                    val quina = ponto(42f * sx, 42f * sy)
                    drawLine(Color.White, quina, ponto(22f * sx, 42f * sy), strokeWidth = 5f * u, cap = StrokeCap.Round, alpha = mira * saida)
                    drawLine(Color.White, quina, ponto(42f * sx, 22f * sy), strokeWidth = 5f * u, cap = StrokeCap.Round, alpha = mira * saida)
                }
            }
        }
        // cifrão no centro da mira: 42% da altura, o mesmo ponto do desenho (viés -0,16)
        Text(
            "$", fontSize = 40.sp, fontWeight = FontWeight.ExtraBold, color = Fundo.copy(alpha = saida),
            modifier = Modifier.align(BiasAlignment(0f, -0.16f))
        )
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = (90 + 14 * nome).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Next Caçador", fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Color.White.copy(alpha = nome * saida))
            Text("de Preços", fontSize = 18.sp, color = Laranja.copy(alpha = nome * saida))
        }
    }
}
