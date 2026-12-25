package com.willian.cacadorprecos.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willian.cacadorprecos.net.Categorias

/** Escolha da categoria e os campos dela. Só a descrição é obrigatória. */
@Composable
fun CategoryFields(tipo: String, attrs: Map<String, String>, onTipo: (String) -> Unit, onAttrs: (Map<String, String>) -> Unit) {
    fun set(k: String, v: String) = onAttrs(HashMap(attrs).also { it[k] = v })

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Categoria", fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Categorias.NOMES.entries.toList().chunked(2).forEach { linha ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                linha.forEach { (k, nome) -> ChipBtn(nome, tipo == k, { onTipo(k) }, Modifier.weight(1f)) }
            }
        }
        if (tipo != Categorias.ELETRO) {
            Text("Campo em branco não é conferido.", fontSize = 12.sp, color = Pal.Muted)
        }
        when (tipo) {
            Categorias.REMEDIO -> {
                Campo("Dosagem", "Ex.: 50mg ou 50mg+12,5mg", attrs["dosagem"]) { set("dosagem", it) }
                Campo("Forma", "Comprimido, xarope, pomada…", attrs["forma"]) { set("forma", it) }
                Campo("Quantidade na embalagem", "Ex.: 30, 120 ml ou 30 g", attrs["qtd"]) { set("qtd", it) }
                Campo("Laboratório", "", attrs["lab"]) { set("lab", it) }
                SwitchRow("Aceitar genérico", "Aparece marcado como genérico", attrs["generico"] == "1", { set("generico", if (it) "1" else "") })
                if (attrs["generico"] == "1") {
                    Campo("Princípio ativo (para achar o genérico)", "Ex.: losartana potássica", attrs["principio"]) { set("principio", it) }
                }
                if (attrs["dosagem"].isNullOrBlank()) {
                    Text("Sem dosagem aqui ou na descrição, o app pode trazer outra dosagem.", fontSize = 12.sp, color = Pal.UpFg)
                }
            }
            Categorias.MOVEL -> {
                Campo("Marca ou linha", "", attrs["marca"]) { set("marca", it) }
                Campo("Portas ou lugares", "Ex.: 6", attrs["portas"]) { set("portas", it) }
                Campo("Medidas em cm", "Ex.: 180 x 200 x 50", attrs["medidas"]) { set("medidas", it) }
                Campo("Tolerância das medidas em %", "Em branco usa 3", attrs["tol"]) { set("tol", it) }
                Campo("Cor", "", attrs["cor"]) { set("cor", it) }
                Campo("Material", "Ex.: MDF", attrs["material"]) { set("material", it) }
            }
            Categorias.OUTROS -> {
                Campo("O anúncio precisa ter", "Separe por vírgula", attrs["precisa"]) { set("precisa", it) }
                Campo("O anúncio não pode ter", "Separe por vírgula", attrs["naopode"]) { set("naopode", it) }
            }
        }
    }
}

@Composable
private fun Campo(rotulo: String, exemplo: String, valor: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = valor.orEmpty(), onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp),
        label = { Text(rotulo) },
        placeholder = { Text(exemplo) }
    )
}
