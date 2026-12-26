package jp.aoiro.keiri.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 使い方マニュアルの1か所。id は画面の /manual#id で開ける */
@Serializable
data class ManualSection(val id: String, val title: String, val text: String)

@Serializable
data class ManualChapter(val id: String, val title: String, val text: String, val sections: List<ManualSection>)

@Serializable
data class ManualRef(val id: String, val title: String, val chapter: String?)

/**
 * AI に読ませる使い方マニュアル。
 * manual.json は frontend/src/manual/content と用語集から作る（frontend で npm run manual:export。ずれていると frontend のテストが落ちる）
 */
class Manual(val chapters: List<ManualChapter>) {
    private val refs: Map<String, ManualRef> = chapters.flatMap { c ->
        listOf(ManualRef(c.id, c.title, null)) + c.sections.map { ManualRef(it.id, it.title, c.title) }
    }.associateBy { it.id }

    /** 本文を入れない、id と題だけの一覧。AI はこれを見て、読むところを選ぶ */
    val toc: String = chapters.joinToString("\n") { c ->
        "■ ${c.title}（${c.id}）\n" + c.sections.joinToString("\n") { "- ${it.id}: ${it.title}" }
    }

    fun ref(id: String): ManualRef? = refs[id]

    /** その id を読むと本文が届く場所（章なら、その中の節もすべて） */
    fun covered(id: String): List<String> =
        chapters.find { it.id == id }?.let { c -> listOf(c.id) + c.sections.map { it.id } } ?: listOfNotNull(ref(id)?.id)

    /** 章の id なら章の全体、節の id ならその節の本文。なければ null */
    fun read(id: String): String? {
        chapters.find { it.id == id }?.let { c ->
            return "# ${c.title} (id: ${c.id})\n${c.text}\n\n" + c.sections.joinToString("\n\n", transform = ::render)
        }
        return chapters.firstNotNullOfOrNull { c -> c.sections.find { it.id == id } }?.let(::render)
    }

    private fun render(s: ManualSection) = "## ${s.title} (id: ${s.id})\n${s.text}"

    companion object {
        fun load(): Manual {
            val source = Manual::class.java.getResource("/manual.json") ?: error("manual.json がありません")
            return Manual(Json.decodeFromString(source.readText()))
        }
    }
}
