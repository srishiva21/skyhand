package io.opensky.android.commands

import java.text.Normalizer
import java.util.Locale

/**
 * Multilingual instant quick-command phrasebook and language instructions,
 * ported from opensky-main/app/languages.js and app/phrases.json.
 * Exact-match only: never fuzzy-matches or acts on fragments.
 */
object LanguagePhrases {
    data class PhraseRow(
        val code: String,
        val label: String,
        val down: List<String>,
        val up: List<String>,
        val calculator: List<String>,
        val browser: List<String>,
        val listening: String,
        val working: String,
        val done: String
    )

    private val DIACRITICS_AR = Regex("[\u064B-\u0652\u0640]")
    private val TRAILING_PUNCT = Regex("[。.!！?？؟۔।።]+$")
    private val MULTI_SPACE = Regex("\\s+")

    val catalog: List<PhraseRow> = listOf(
        PhraseRow("en", "English", listOf("Scroll down"), listOf("Scroll up"), listOf("Open calculator"), listOf("Open browser"), "Listening", "Working", "Done"),
        PhraseRow("es", "Spanish", listOf("Desplázate hacia abajo", "Desplázate abajo", "Desplaza hacia abajo", "Baja la página"), listOf("Desplázate hacia arriba", "Desplázate arriba", "Desplaza hacia arriba", "Sube la página"), listOf("Abre la calculadora"), listOf("Abre el navegador"), "Escuchando", "En curso", "Listo"),
        PhraseRow("fr", "French", listOf("Défile vers le bas", "Fais défiler vers le bas", "Faites défiler vers le bas"), listOf("Défile vers le haut", "Fais défiler vers le haut", "Faites défiler vers le haut"), listOf("Ouvre la calculatrice"), listOf("Ouvre le navigateur"), "Écoute", "En cours", "Terminé"),
        PhraseRow("de", "German", listOf("Scrolle nach unten", "Scroll nach unten", "Nach unten scrollen"), listOf("Scrolle nach oben", "Scroll nach oben", "Nach oben scrollen"), listOf("Öffne den Taschenrechner", "Rechner öffnen"), listOf("Öffne den Browser", "Browser öffnen"), "Hört zu", "In Arbeit", "Erledigt"),
        PhraseRow("pt-BR", "Portuguese (Brazil)", listOf("Role para baixo", "Rolar para baixo"), listOf("Role para cima", "Rolar para cima"), listOf("Abrir calculadora", "Abra a calculadora"), listOf("Abrir navegador", "Abra o navegador"), "Ouvindo", "Trabalhando", "Pronto"),
        PhraseRow("it", "Italian", listOf("Scorri verso il basso", "Scorri giù"), listOf("Scorri verso l'alto", "Scorri su"), listOf("Apri la calcolatrice"), listOf("Apri il browser"), "In ascolto", "In corso", "Fatto"),
        PhraseRow("nl", "Dutch", listOf("Scroll naar beneden", "Omlaag scrollen"), listOf("Scroll naar boven", "Omhoog scrollen"), listOf("Open de rekenmachine"), listOf("Open de browser"), "Luisteren", "Bezig", "Klaar"),
        PhraseRow("ru", "Russian", listOf("Прокрути вниз", "Прокрутить вниз"), listOf("Прокрути вверх", "Прокрутить вверх"), listOf("Открой калькулятор"), listOf("Открой браузер"), "Слушаю", "Выполняю", "Готово"),
        PhraseRow("ar", "Arabic", listOf("مرر للأسفل", "مرر لأسفل", "مرر إلى الأسفل", "انزل للأسفل"), listOf("مرر للأعلى", "مرر لأعلى", "مرر إلى الأعلى", "اصعد للأعلى"), listOf("افتح الآلة الحاسبة", "افتح الحاسبة", "افتح الالة الحاسبة", "إفتح الآلة الحاسبة", "إفتح الحاسبة"), listOf("افتح المتصفح"), "أستمع", "جارٍ التنفيذ", "تم"),
        PhraseRow("hi", "Hindi", listOf("नीचे स्क्रॉल करें", "नीचे स्क्रॉल करो", "नीचे जाओ"), listOf("ऊपर स्क्रॉल करें", "ऊपर स्क्रॉल करो", "ऊपर जाओ"), listOf("कैलकुलेटर खोलें", "कैलकुलेटर खोलो"), listOf("ब्राउज़र खोलें", "ब्राउज़र खोलो"), "सुन रहा है", "काम जारी है", "हो गया"),
        PhraseRow("bn", "Bengali", listOf("নিচে স্ক্রল করো", "নিচে স্ক্রল করুন"), listOf("উপরে স্ক্রল করো", "উপরে স্ক্রল করুন"), listOf("ক্যালকুলেটর খোলো", "ক্যালকুলেটর খুলুন"), listOf("ব্রাউজার খোলো", "ব্রাউজার খুলুন"), "শুনছি", "কাজ চলছে", "হয়েছে"),
        PhraseRow("sw", "Swahili", listOf("Sogeza chini", "Teremka chini"), listOf("Sogeza juu", "Panda juu"), listOf("Fungua kikokotoo"), listOf("Fungua kivinjari"), "Inasikiliza", "Inafanya kazi", "Imekamilika"),
        PhraseRow("zh", "Chinese (Simplified)", listOf("向下滚动", "往下滚", "向下滑"), listOf("向上滚动", "往上滚", "向上滑"), listOf("打开计算器"), listOf("打开浏览器"), "正在聆听", "正在执行", "已完成"),
        PhraseRow("zh-Hant", "Chinese (Traditional)", listOf("向下捲動", "往下捲"), listOf("向上捲動", "往上捲"), listOf("開啟計算機", "打開計算機"), listOf("開啟瀏覽器", "打開瀏覽器"), "正在聆聽", "正在執行", "已完成"),
        PhraseRow("ja", "Japanese", listOf("下にスクロール", "下へスクロール"), listOf("上にスクロール", "上へスクロール"), listOf("電卓を開く", "計算機を開く"), listOf("ブラウザを開く"), "聞き取り中", "実行中", "完了"),
        PhraseRow("ko", "Korean", listOf("아래로 스크롤", "아래로 내려"), listOf("위로 스크롤", "위로 올려"), listOf("계산기 열어", "계산기 열기"), listOf("브라우저 열어", "브라우저 열기"), "듣는 중", "작업 중", "완료"),
        PhraseRow("tr", "Turkish", listOf("Aşağı kaydır"), listOf("Yukarı kaydır"), listOf("Hesap makinesini aç"), listOf("Tarayıcıyı aç"), "Dinliyor", "Çalışıyor", "Tamam"),
        PhraseRow("pl", "Polish", listOf("Przewiń w dół"), listOf("Przewiń w górę"), listOf("Otwórz kalkulator"), listOf("Otwórz przeglądarkę"), "Słucham", "Pracuję", "Gotowe"),
        PhraseRow("vi", "Vietnamese", listOf("Cuộn xuống"), listOf("Cuộn lên"), listOf("Mở máy tính"), listOf("Mở trình duyệt"), "Đang nghe", "Đang thực hiện", "Xong"),
        PhraseRow("id", "Indonesian", listOf("Gulir ke bawah"), listOf("Gulir ke atas"), listOf("Buka kalkulator"), listOf("Buka browser"), "Mendengarkan", "Memproses", "Selesai"),
        PhraseRow("uk", "Ukrainian", listOf("Прокрути вниз"), listOf("Прокрути вгору"), listOf("Відкрий калькулятор"), listOf("Відкрий браузер"), "Слухаю", "Виконую", "Готово"),
        PhraseRow("fa", "Persian", listOf("به پایین برو", "به پایین پیمایش کن", "به پایین اسکرول کن"), listOf("به بالا برو", "به بالا پیمایش کن", "به بالا اسکرول کن"), listOf("ماشین حساب را باز کن", "ماشین‌حساب را باز کن"), listOf("مرورگر را باز کن"), "در حال شنیدن", "در حال اجرا", "انجام شد")
    )

    private val supportedCodes: Set<String> = buildSet {
        add("auto")
        add("zh-Hans")
        add("pt-PT")
        for (row in catalog) add(row.code)
    }

    private data class PhraseHit(val command: String, val languages: MutableSet<String>)

    private val shortcutMap: Map<String, PhraseHit> = buildMap {
        for (row in catalog) {
            val langBucket = shortcutLanguage(row.code)
            fun addAll(cmd: String, phrases: List<String>) {
                for (p in phrases) {
                    val key = normalize(p)
                    val existing = get(key)
                    if (existing != null) {
                        check(existing.command == cmd) { "Conflicting shortcut: $p" }
                        existing.languages.add(langBucket)
                    } else {
                        put(key, PhraseHit(cmd, mutableSetOf(langBucket)))
                    }
                }
            }
            addAll("down", row.down)
            addAll("up", row.up)
            addAll("calculator", row.calculator)
            addAll("browser", row.browser)
        }
    }

    fun normalize(text: String): String {
        return Normalizer.normalize(text, Normalizer.Form.NFC)
            .lowercase(Locale.ROOT)
            .replace('’', '\'')
            .replace(DIACRITICS_AR, "")
            .replace(MULTI_SPACE, " ")
            .trimEnd()
            .replace(TRAILING_PUNCT, "")
            .trim()
    }

    fun languageCode(value: String?): String {
        val v = value?.trim().orEmpty()
        return if (v in supportedCodes) v else "auto"
    }

    private fun shortcutLanguage(id: String): String = when (id) {
        "zh-Hant", "zh-Hans" -> "zh"
        "pt-PT" -> "pt-BR"
        else -> id
    }

    fun chineseCommands(language: String?): Boolean =
        languageCode(language) in setOf("auto", "zh", "zh-Hans", "zh-Hant")

    fun quickCommand(text: String, language: String = "auto"): ActionStep? {
        val hit = shortcutMap[normalize(text)] ?: return null
        val id = languageCode(language)
        if (id != "auto" && shortcutLanguage(id) !in hit.languages && "en" !in hit.languages) {
            return null
        }
        return when (hit.command) {
            "up" -> ActionStep(action = "scroll", dy = -600)
            "down" -> ActionStep(action = "scroll", dy = 600)
            else -> ActionStep(action = "open", text = hit.command)
        }
    }

    fun languageInstructions(value: String?): String {
        val id = languageCode(value)
        val rule = if (id == "auto") {
            "Reply in the language of the latest spoken or typed request, regardless of the screen language."
        } else {
            val label = catalog.firstOrNull { it.code == id }?.label ?: id
            "Expect spoken and typed requests in $label and reply in $label."
        }
        return "$rule Honor explicit language requests. Preserve literal text, names and UI labels. Keep tool names, parameters, app IDs and shortcut keys unchanged."
    }
}
