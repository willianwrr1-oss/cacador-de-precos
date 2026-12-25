package com.willian.cacadorprecos.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.willian.cacadorprecos.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

/** Versão publicada nas Releases do GitHub. */
data class Release(
    val versao: String,
    val codigo: Long,
    val data: String,
    val novidades: String,
    val url: String,
    val tamanho: Long
)

data class UpdateState(
    val verificando: Boolean = false,
    val ultima: Long = 0L,
    val achada: Release? = null,
    val ignorada: Long = 0L,
    /** "pedir", "abrir", "dia" ou "semana" */
    val freq: String = "abrir",
    val hora: Int = 9,
    val minuto: Int = 0,
    val mensagem: String? = null,
    val erro: Boolean = false,
    val baixando: Boolean = false,
    /** De 0 a 1; negativo quando o tamanho é desconhecido. */
    val progresso: Float = 0f,
    val falhaDownload: String? = null,
    val pronto: Boolean = false
) {
    val nova: Release? get() = achada?.takeIf { it.codigo > BuildConfig.VERSION_CODE }
    /** Mostra o selo verde? */
    val selo: Boolean get() = nova.let { it != null && it.codigo != ignorada }
}

/**
 * Procura versão nova nas Releases do repositório, baixa o APK dentro do app e abre o instalador.
 * Nada é baixado sem o usuário tocar em "Atualizar agora".
 */
object Updater {
    private const val APK = "CacadorDePrecos.apk"
    private const val TAM_MINIMO = 500_000L

    private val escopo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun start(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("updater", Context.MODE_PRIVATE)
        prefs = p
        _state.value = UpdateState(
            ultima = p.getLong("ultima", 0L),
            achada = p.getString("achada", null)?.let { lerGuardada(it) },
            ignorada = p.getLong("ignorada", 0L),
            freq = p.getString("freq", "abrir") ?: "abrir",
            hora = p.getInt("hora", 9),
            minuto = p.getInt("minuto", 0)
        )
    }

    // ---------- opções ----------

    fun setFreq(f: String) {
        prefs?.edit()?.putString("freq", f)?.apply()
        _state.update { it.copy(freq = f) }
    }

    fun setHorario(h: Int, m: Int) {
        prefs?.edit()?.putInt("hora", h)?.putInt("minuto", m)?.apply()
        _state.update { it.copy(hora = h, minuto = m) }
    }

    fun ignorar(codigo: Long) {
        prefs?.edit()?.putLong("ignorada", codigo)?.apply()
        _state.update { it.copy(ignorada = codigo) }
    }

    // ---------- verificação ----------

    /** Chamada quando o app abre ou volta ao primeiro plano. */
    fun autoVerificar() {
        val p = prefs ?: return
        val s = _state.value
        if (s.verificando || s.baixando) return
        if (devido(s.freq, s.hora, s.minuto, p.getLong("auto", 0L), System.currentTimeMillis())) {
            p.edit().putLong("auto", System.currentTimeMillis()).apply()
            verificar(silencioso = true)
        }
    }

    /** Já passou a hora da próxima busca automática? */
    fun devido(freq: String, hora: Int, minuto: Int, ultimaAuto: Long, agora: Long): Boolean {
        if (freq == "abrir") return agora - ultimaAuto > 5 * 60_000L
        if (freq != "dia" && freq != "semana") return false
        val c = Calendar.getInstance()
        c.timeInMillis = agora
        c.set(Calendar.HOUR_OF_DAY, hora)
        c.set(Calendar.MINUTE, minuto)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        if (c.timeInMillis > agora) c.add(Calendar.DAY_OF_MONTH, -1)
        if (freq == "semana") c.add(Calendar.DAY_OF_MONTH, -6)
        return ultimaAuto < c.timeInMillis
    }

    fun verificar(silencioso: Boolean = false) {
        if (_state.value.verificando) return
        _state.update { it.copy(verificando = true, mensagem = null, erro = false, falhaDownload = null) }
        escopo.launch {
            try {
                val txt = consultar()
                val r = lerRelease(txt) ?: throw IOException("A última Release não tem o APK ou a tag está fora do formato v1.0.0-123.")
                val agora = System.currentTimeMillis()
                prefs?.edit()?.putLong("ultima", agora)?.putString("achada", guardar(r))?.apply()
                val nova = r.codigo > BuildConfig.VERSION_CODE
                _state.update {
                    it.copy(
                        verificando = false, ultima = agora, achada = r,
                        mensagem = if (nova) null else "Você está na versão mais recente."
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(verificando = false, mensagem = if (silencioso) null else motivo(e), erro = !silencioso) }
            }
        }
    }

    private fun consultar(): String {
        val c = URL("https://api.github.com/repos/" + BuildConfig.UPDATE_REPO + "/releases/latest").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "CacadorDePrecos")
            when (val cod = c.responseCode) {
                200 -> return c.inputStream.bufferedReader().use { it.readText() }
                404 -> throw IOException("Nenhuma Release encontrada. O repositório precisa ser público e ter ao menos uma versão publicada.")
                403, 429 -> throw IOException("O GitHub limitou as consultas por alguns minutos. Tente de novo mais tarde.")
                else -> throw IOException("O GitHub respondeu com erro $cod.")
            }
        } finally {
            c.disconnect()
        }
    }

    /** Tag no formato v1.9.0-29970000: o número depois do último hífen é o versionCode. */
    fun lerRelease(txt: String): Release? {
        val o = JSONObject(txt)
        val m = Regex("""^v?(.+)-(\d+)$""").find(o.optString("tag_name")) ?: return null
        val a = o.optJSONArray("assets") ?: return null
        val apk = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) } ?: return null
        val d = o.optString("published_at").take(10).split("-")
        return Release(
            versao = m.groupValues[1],
            codigo = m.groupValues[2].toLongOrNull() ?: return null,
            data = if (d.size == 3) d[2] + "/" + d[1] + "/" + d[0] else "",
            novidades = (if (o.isNull("body")) "" else o.optString("body")).replace("\r", "").substringBefore("versionCode:").trim(),
            url = apk.optString("browser_download_url"),
            tamanho = apk.optLong("size")
        )
    }

    private fun guardar(r: Release): String =
        JSONObject().put("v", r.versao).put("c", r.codigo).put("d", r.data).put("n", r.novidades)
            .put("u", r.url).put("t", r.tamanho).toString()

    private fun lerGuardada(txt: String): Release? =
        try {
            val o = JSONObject(txt)
            Release(o.getString("v"), o.getLong("c"), o.optString("d"), o.optString("n"), o.getString("u"), o.optLong("t"))
        } catch (e: Exception) {
            null
        }

    // ---------- download e instalação ----------

    private fun pasta(ctx: Context) = File(ctx.cacheDir, "update")

    /** Apaga o APK baixado. Chamada toda vez que o app abre. */
    fun limpar(ctx: Context) {
        if (_state.value.baixando) return
        try {
            pasta(ctx).deleteRecursively()
        } catch (e: Exception) {
            // tenta de novo na próxima abertura
        }
        _state.update { it.copy(pronto = false) }
    }

    fun atualizar(context: Context) {
        val ctx = context.applicationContext
        val r = _state.value.nova ?: return
        if (_state.value.baixando) return
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            _state.update {
                it.copy(mensagem = "Ative a permissão \"Instalar apps desconhecidos\" para o Next Caçador de Preços, volte e toque de novo em Atualizar agora.", erro = false)
            }
            try {
                ctx.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) {
                _state.update { it.copy(mensagem = "Abra Configurações > Apps > Next Caçador de Preços e permita instalar apps desconhecidos.", erro = true) }
            }
            return
        }
        _state.update { it.copy(baixando = true, progresso = 0f, falhaDownload = null, mensagem = null, pronto = false) }
        escopo.launch {
            try {
                val apk = baixar(ctx, r)
                conferir(ctx, apk)
                _state.update { it.copy(baixando = false, pronto = true) }
                instalar(ctx)
            } catch (e: Exception) {
                try {
                    pasta(ctx).deleteRecursively()
                } catch (x: Exception) {
                    // sem efeito
                }
                _state.update { it.copy(baixando = false, pronto = false, falhaDownload = motivo(e)) }
            }
        }
    }

    /** Baixa só por https, seguindo os redirecionamentos do GitHub para o servidor de arquivos. */
    private fun baixar(ctx: Context, r: Release): File {
        val dir = pasta(ctx)
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Sem espaço para baixar a atualização.")
        val destino = File(dir, APK)
        var atual = URL(r.url)
        for (salto in 0 until 6) {
            if (atual.protocol != "https") throw IOException("O endereço do APK não é seguro (https).")
            val c = atual.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "CacadorDePrecos")
                val cod = c.responseCode
                if (cod in 300..399) {
                    val prox = c.getHeaderField("Location") ?: throw IOException("Redirecionamento sem destino.")
                    atual = URL(atual, prox)
                    continue
                }
                if (cod != 200) throw IOException("O download respondeu com erro $cod.")
                val total = if (c.contentLengthLong > 0) c.contentLengthLong else r.tamanho
                var feito = 0L
                var aviso = 0L
                c.inputStream.use { ent ->
                    destino.outputStream().use { sai ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ent.read(buf)
                            if (n < 0) break
                            sai.write(buf, 0, n)
                            feito += n
                            val t = System.currentTimeMillis()
                            if (t - aviso > 150) {
                                aviso = t
                                val p = if (total > 0) (feito.toFloat() / total).coerceIn(0f, 1f) else -1f
                                _state.update { it.copy(progresso = p) }
                            }
                        }
                    }
                }
                if (feito < TAM_MINIMO || (total > 0 && feito != total)) throw IOException("O arquivo veio incompleto. Tente de novo.")
                return destino
            } finally {
                c.disconnect()
            }
        }
        throw IOException("Redirecionamentos demais no download.")
    }

    /** O arquivo precisa ser este app, mais novo e assinado com a mesma chave. */
    private fun conferir(ctx: Context, apk: File) {
        val pm = ctx.packageManager
        val novo = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw IOException("O arquivo baixado não é um APK válido.")
        if (novo.packageName != ctx.packageName) throw IOException("O arquivo baixado é de outro aplicativo.")
        if (novo.longVersionCode <= BuildConfig.VERSION_CODE) throw IOException("O arquivo baixado não é mais novo que o instalado.")
        val a = assinaturas(novo)
        val b = assinaturas(pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES))
        if (a.isNotEmpty() && b.isNotEmpty() && a.intersect(b).isEmpty()) {
            throw IOException("A assinatura do APK é diferente da instalada; o Android recusaria a atualização.")
        }
    }

    private fun assinaturas(p: PackageInfo): Set<String> =
        p.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet() ?: emptySet()

    /** Abre o instalador do Android com o APK já baixado. */
    fun instalar(ctx: Context) {
        val apk = File(pasta(ctx), APK)
        if (!apk.exists()) {
            _state.update { it.copy(pronto = false) }
            return
        }
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".updates", apk)
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            _state.update { it.copy(falhaDownload = "Não foi possível abrir o instalador: " + motivo(e)) }
        }
    }

    private fun motivo(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "Sem conexão com a internet."
        is java.net.SocketTimeoutException -> "A conexão demorou demais. Tente de novo."
        else -> e.message ?: e.javaClass.simpleName
    }
}
