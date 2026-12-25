package com.willian.cacadorprecos.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.willian.cacadorprecos.data.AppState
import com.willian.cacadorprecos.data.ProductLink
import com.willian.cacadorprecos.data.Repo
import com.willian.cacadorprecos.data.Stores
import com.willian.cacadorprecos.net.Matcher
import com.willian.cacadorprecos.net.Nivel
import com.willian.cacadorprecos.net.PriceParser
import com.willian.cacadorprecos.work.Checker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONTokener
import java.util.Locale

/** O que foi lido na página aberta, para o usuário conferir antes de guardar. */
private class Lido(val url: String, val titulo: String, val preco: Double?, val confere: Boolean)

/** Navegador visível: o usuário abre a página da loja e o app lê o preço do que está na tela. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReaderScreen(state: AppState, id: String, url: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val escopo = rememberCoroutineScope()
    val p = state.products.firstOrNull { it.id == id }
    var host by remember { mutableStateOf("Abrindo…") }
    var lendo by remember { mutableStateOf(false) }
    var lido by remember { mutableStateOf<Lido?>(null) }

    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            webViewClient = object : WebViewClient() {
                // fica dentro do app: não abre o aplicativo da loja
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val e = request.url.scheme?.lowercase().orEmpty()
                    return e != "http" && e != "https"
                }

                override fun onPageFinished(view: WebView, u: String) {
                    host = Stores.nameFor(u)
                }
            }
            loadUrl(url)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            web.stopLoading()
            web.destroy()
        }
    }
    BackHandler { if (web.canGoBack()) web.goBack() else onBack() }

    fun ler() {
        if (lendo || p == null) return
        if (Uri.parse(web.url ?: url).host.orEmpty().contains("google.")) {
            Toast.makeText(ctx, "Abra o anúncio no site da loja antes de usar o preço.", Toast.LENGTH_LONG).show()
            return
        }
        lendo = true
        web.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { raw ->
            val u = web.url ?: url
            escopo.launch {
                val r = withContext(Dispatchers.Default) {
                    try {
                        val html = JSONTokener(raw).nextValue() as? String ?: ""
                        val m = Matcher.de(p)
                        val pg = PriceParser.lerPagina(html, m)
                        Lido(u, pg.titulo, pg.preco, m.temCodigoEm(pg.identificacao) || m.avaliar(pg.titulo).nivel != Nivel.NAO)
                    } catch (e: Exception) {
                        Lido(u, "", null, false)
                    }
                }
                lido = r
                lendo = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Header(
            title = host,
            subtitle = "Abra a página do produto e toque em Usar este preço.",
            leading = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = Color.White)
                }
            }
        )
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
        Button(
            onClick = { ler() },
            enabled = !lendo,
            modifier = Modifier.fillMaxWidth().padding(12.dp).height(50.dp),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Pal.Teal, contentColor = Color.White)
        ) { Text(if (lendo) "Lendo…" else "Usar este preço", fontWeight = FontWeight.Bold) }
    }

    val l = lido
    if (l != null) {
        var texto by remember(l) {
            mutableStateOf(if (l.preco == null) "" else String.format(Locale("pt", "BR"), "%.2f", l.preco))
        }
        var erro by remember(l) { mutableStateOf(false) }
        var acompanhar by remember(l) { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { lido = null },
            title = { Text("Guardar este preço?") },
            text = {
                Column {
                    if (l.titulo.isNotBlank()) Text(l.titulo, fontSize = 13.sp, color = Pal.FlatFg, maxLines = 3)
                    if (!l.confere) {
                        Text(
                            "Não reconheci o produto nesta página. Confira se é o item certo.",
                            fontSize = 12.sp, color = Pal.UpFg, modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = texto, onValueChange = { texto = it; erro = false },
                        singleLine = true, isError = erro,
                        label = { Text("Preço em R$") },
                        supportingText = {
                            Text(
                                if (erro) "Digite o valor. Exemplo: 1.599,00"
                                else if (l.preco == null) "Não achei o preço sozinho: digite o que aparece na tela."
                                else "Confira com o valor da tela e corrija se precisar."
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal)
                    )
                    SwitchRow("Acompanhar este link", "O app volta a ler esta página nas próximas pesquisas", acompanhar, { acompanhar = it })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val v = PriceParser.parseMoney(texto)
                    if (v == null) erro = true else {
                        Checker.registrarManual(ctx, id, Stores.nameFor(l.url), v, l.url, l.titulo)
                        if (acompanhar && l.url.startsWith("http")) {
                            Repo.editProduct(id) { pr ->
                                if (pr.links.any { it.url == l.url }) pr
                                else pr.copy(links = pr.links + ProductLink(Stores.nameFor(l.url), l.url))
                            }
                        }
                        Toast.makeText(ctx, "Preço guardado", Toast.LENGTH_SHORT).show()
                        lido = null
                        onBack()
                    }
                }) { Text("Guardar", color = Pal.Teal, fontWeight = FontWeight.Bold) }
            },
            dismissButton = { TextButton(onClick = { lido = null }) { Text("Cancelar") } }
        )
    }
}
