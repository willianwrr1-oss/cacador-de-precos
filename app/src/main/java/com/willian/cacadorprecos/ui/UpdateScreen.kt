package com.willian.cacadorprecos.ui

import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willian.cacadorprecos.BuildConfig
import com.willian.cacadorprecos.data.Fmt
import com.willian.cacadorprecos.update.Release
import com.willian.cacadorprecos.update.UpdateState
import com.willian.cacadorprecos.update.Updater

private val SeloVerde = Color(0xFF1D9E75)
private val SeloAmarelo = Color(0xFFFAC775)

/** Selo de versão nova: círculo verde com "!" amarelo e halo que pulsa. */
@Composable
fun UpdateBadge(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val animar = remember {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    Box(modifier.size(22.dp), contentAlignment = Alignment.Center) {
        if (animar) Halo()
        Box(Modifier.size(15.dp).background(SeloVerde, CircleShape), contentAlignment = Alignment.Center) {
            Text("!", color = SeloAmarelo, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun Halo() {
    val t = rememberInfiniteTransition(label = "halo")
    val f by t.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart), label = "halo"
    )
    Box(
        Modifier
            .size(15.dp)
            .graphicsLayer {
                scaleX = 1f + 0.6f * f
                scaleY = 1f + 0.6f * f
                alpha = 0.55f * (1f - f)
            }
            .background(SeloVerde, CircleShape)
    )
}

@Composable
fun UpdateScreen(s: UpdateState, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val nova = s.nova
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(
            title = "Update",
            subtitle = "Atualização do aplicativo pelo GitHub.",
            leading = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = Color.White)
                }
            }
        )
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            AppCard {
                SectionLabel("Versão instalada")
                Text(BuildConfig.VERSION_NAME, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    if (s.ultima > 0L) "Última verificação: " + Fmt.time(s.ultima) else "Ainda não verificado.",
                    fontSize = 13.sp, color = Pal.Muted
                )
                val msg = s.mensagem
                if (msg != null) {
                    Text(
                        msg, fontSize = 13.sp, lineHeight = 19.sp, color = if (s.erro) Pal.UpFg else Pal.GoodFg,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = { Updater.verificar() },
                    enabled = !s.verificando && !s.baixando,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(if (s.verificando) "Verificando…" else "Verificar agora", fontWeight = FontWeight.Bold) }
            }

            if (nova != null) NovaVersao(s, nova, onBack)

            AppCard {
                Text("Busca automática", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "Procura versão nova quando o app é aberto ou volta para a tela. Nada é baixado sem você tocar em Atualizar agora.",
                    fontSize = 12.sp, color = Pal.Muted, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp, bottom = 12.dp)
                )
                listOf(
                    listOf("pedir" to "Só quando eu pedir", "abrir" to "Sempre que abrir"),
                    listOf("dia" to "Uma vez por dia", "semana" to "Uma vez por semana")
                ).forEach { linha ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        linha.forEach { (k, rotulo) ->
                            ChipBtn(rotulo, s.freq == k, { Updater.setFreq(k) }, Modifier.weight(1f))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                if (s.freq == "dia" || s.freq == "semana") {
                    TextButton(onClick = {
                        TimePickerDialog(ctx, { _, h, m -> Updater.setHorario(h, m) }, s.hora, s.minuto, true).show()
                    }) {
                        Text(
                            "A partir das " + s.hora.toString().padStart(2, '0') + ":" + s.minuto.toString().padStart(2, '0') + " (alterar)",
                            color = Pal.Teal, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NovaVersao(s: UpdateState, r: Release, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val ignorada = r.codigo == s.ignorada
    AppCard(borderColor = SeloVerde) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Nova versão " + r.versao, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
            if (!ignorada) UpdateBadge()
        }
        val detalhe = listOf(r.data, if (r.tamanho > 0) Fmt.mb(r.tamanho) else "").filter { it.isNotBlank() }.joinToString(" · ")
        if (detalhe.isNotBlank()) Text(detalhe, fontSize = 12.sp, color = Pal.Muted)
        if (r.novidades.isNotBlank()) {
            Text(r.novidades, fontSize = 13.sp, lineHeight = 20.sp, color = Pal.FlatFg, modifier = Modifier.padding(top = 10.dp))
        }
        Spacer(Modifier.height(14.dp))

        if (s.baixando) {
            if (s.progresso >= 0f) {
                LinearProgressIndicator(progress = { s.progresso }, modifier = Modifier.fillMaxWidth().height(8.dp), color = Pal.Teal)
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(8.dp), color = Pal.Teal)
            }
            Text(
                if (s.progresso >= 0f) "Baixando… " + (s.progresso * 100).toInt() + "%" else "Baixando…",
                fontSize = 13.sp, color = Pal.Muted, modifier = Modifier.padding(top = 6.dp)
            )
        } else {
            Button(
                onClick = { if (s.pronto) Updater.instalar(ctx) else Updater.atualizar(ctx) },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Pal.Teal, contentColor = Color.White)
            ) { Text(if (s.pronto) "Instalar" else "Atualizar agora", fontWeight = FontWeight.Bold) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text("Agora não", color = Pal.Muted) }
                TextButton(onClick = { Updater.ignorar(if (ignorada) 0L else r.codigo) }) {
                    Text(if (ignorada) "Voltar a avisar" else "Ignorar esta versão", color = Pal.Muted)
                }
            }
        }

        val falha = s.falhaDownload
        if (falha != null) {
            Text(falha, fontSize = 13.sp, lineHeight = 19.sp, color = Pal.UpFg, modifier = Modifier.padding(top = 4.dp))
            OutlinedButton(
                onClick = {
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(r.url)))
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "Nenhum navegador encontrado", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) { Text("Baixar pelo navegador", fontWeight = FontWeight.Bold) }
        }
        Text(
            "A atualização entra por cima do app instalado e mantém produtos, histórico e ajustes. No fim, o Android pede sua confirmação.",
            fontSize = 12.sp, color = Pal.Muted, lineHeight = 18.sp, modifier = Modifier.padding(top = 8.dp)
        )
    }
}
