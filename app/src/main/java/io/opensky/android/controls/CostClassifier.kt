package io.opensky.android.controls

import io.opensky.android.commands.ActionEffect
import io.opensky.android.commands.ActionStep

/**
 * Exact 15-language risk classifier ported from opensky-main/app/controls/cost.js,
 * enhanced with Android app package categories (banking, messengers, terminals, installers).
 *
 * Local facts come first (control label, foreground app, key chord).
 * A model's declared `effect` can ONLY escalate risk — it can NEVER suppress a local check.
 */
enum class ReviewMode(val wire: String) {
    MATTERS("matters"),
    ALL("all"),
    NEVER("never");

    companion object {
        fun fromWire(value: String?): ReviewMode =
            entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) } ?: MATTERS
    }
}

enum class RiskKind(val wire: String) {
    PAY("pay"),
    DELETE("delete"),
    RUN("run"),
    SEND("send"),
    RECORD("record"),
    MOVE("move"),
    AGREE("agree"),
    UNKNOWN("unknown")
}

object CostClassifier {
    private val PRIORITY = listOf(
        RiskKind.PAY,
        RiskKind.DELETE,
        RiskKind.RUN,
        RiskKind.SEND,
        RiskKind.RECORD,
        RiskKind.MOVE,
        RiskKind.AGREE
    )

    private val LATIN_WORDS: List<Pair<RiskKind, List<String>>> = listOf(
        RiskKind.PAY to listOf(
            "pay(?:ment)?", "buy", "purchase", "check ?out", "subscribe", "donate",
            "transfer", "withdraw", "bid", "book(?: (?:now|it|this|room|flight|ticket|table).*)?",
            "reserve", "order(?: now)?$",
            "(?:place|complete|submit|confirm) (?:your |my |the )?(?:order|booking|payment|purchase)",
            "pagar", "comprar", "payer", "acheter", "commander", "bezahlen", "kaufen",
            "kostenpflichtig", "paga", "acquista", "betalen", "kopen",
            "оплатить", "купить", "zapłać", "kup"
        ),
        RiskKind.DELETE to listOf(
            "delete", "remove", "erase", "trash", "discard", "uninstall", "wipe", "destroy",
            "don[’']?t save", "clear (?:all|history|data)", "empty (?:trash|bin|recycle bin)",
            "(?:close|deactivate) account", "reset (?:all|everything|settings|device|this phone)",
            "format (?:disk|drive|card|storage)",
            "eliminar", "borrar", "supprimer", "effacer", "löschen", "entfernen",
            "excluir", "apagar", "elimina", "verwijderen", "удалить", "usuń"
        ),
        RiskKind.SEND to listOf(
            "send", "post", "publish", "share", "submit", "tweet", "invite", "call", "dial",
            "enviar", "publicar", "compartir", "compartilhar", "envoyer", "publier", "partager",
            "senden", "veröffentlichen", "teilen", "invia", "pubblica", "condividi",
            "verzenden", "delen", "отправить", "опубликовать", "wyślij"
        ),
        RiskKind.MOVE to listOf(
            "move", "rename", "new folder with selection", "replace"
        ),
        RiskKind.AGREE to listOf(
            "allow", "authori[sz]e", "approve", "grant", "install",
            "sign(?: (?:now|here|document))?$", "deploy", "merge", "i agree", "accept"
        )
    )

    private val LATIN_PATTERNS: List<Pair<RiskKind, Regex>> = LATIN_WORDS.map { (kind, words) ->
        kind to Regex(
            "(?<![\\p{L}\\p{N}])(?:" + words.joinToString("|") + ")(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE
        )
    }

    private val UNSPACED_PATTERNS: Map<RiskKind, Regex> = mapOf(
        RiskKind.PAY to Regex("支付|付款|购买|購買|下单|下單|订购|訂購|結帳|结账|結賬|購入|注文|支払|予約する|결제|구매|주문|지불|ادفع|شراء|دفع|भुगतान|खरीद"),
        RiskKind.DELETE to Regex("删除|刪除|移除|清空|卸载|解除安裝|削除|消去|ゴミ箱|삭제|제거|비우기|حذف|हटाएं|मिटाएं"),
        RiskKind.SEND to Regex("发送|發送|傳送|发布|發佈|發布|分享|提交|送信|投稿|共有|公開|보내기|전송|게시|공유|제출|إرسال|نشر|مشاركة|भेजें|साझा"),
        RiskKind.MOVE to Regex("移动|移動|重命名|重新命名|名前を変更|이동|이름 변경"),
        RiskKind.AGREE to Regex("授权|授權|允许|允許|批准|安装|安裝|許可|承認|インストール|허용|승인|설치")
    )

    private val HARMLESS = Regex(
        "^(?:orders|order (?:by|history)|posts$|bookings$|payments?$|shared|move (?:up|down)|call (?:log|history)|missed calls?)$",
        RegexOption.IGNORE_CASE
    )
    private val FORMAT_CHARS = Regex("\\p{Cf}")
    private val SHELL_DANGER = Regex(
        "\\b(?:rm\\s+-rf|sudo\\b|chmod\\s+777|powershell\\s+-enc|curl\\s+[^|]+\\|\\s*(?:sh|bash)|wget\\s+[^|]+\\|\\s*(?:sh|bash))",
        RegexOption.IGNORE_CASE
    )

    private val TERMINALS = Regex(
        "termux|connectbot|juicessh|terminal|(?:^|\\.)(?:shell|ssh|adb)(?:\\.|$)",
        RegexOption.IGNORE_CASE
    )
    private val MESSENGERS = Regex(
        "whatsapp|telegram|signal|slack|discord|teams|messenger|orca|wechat|(?:^|\\.)line(?:\\.|$)|kakao|viber|skype|zoom|(?:^|\\.)(?:mms|sms|mail)(?:\\.|$)|messaging|gmail|outlook|instagram|snapchat|twitter|x\\.android",
        RegexOption.IGNORE_CASE
    )
    private val MAIL_APPS = Regex(
        "gmail|outlook|k9mail|thunderbird|protonmail|(?:^|\\.)mail(?:\\.|$)",
        RegexOption.IGNORE_CASE
    )
    private val BANKING_AND_PAY = Regex(
        "gpay|nbu\\.paisa|phonepe|paytm|paypal|venmo|cashapp|squareup\\.cash|wallet|samsung\\.android\\.spay|bank|(?:^|\\.)(?:upi|cred)(?:\\.|$)|cred\\.club|stripe|razorpay|binance|coinbase|robinhood",
        RegexOption.IGNORE_CASE
    )
    private val INSTALLERS = Regex("packageinstaller|vending|settings", RegexOption.IGNORE_CASE)
    private val FILES_APPS = Regex("documentsui|files|filemanager|myfiles", RegexOption.IGNORE_CASE)

    private val SAFE_KEY = Regex(
        "^(?:tab|shift\\+tab|escape|left|right|up|down|home|end|pageup|pagedown|primary\\+[lfta=\\-1-9]|ctrl\\+(?:shift\\+)?tab)$",
        RegexOption.IGNORE_CASE
    )
    private val EDITING_KEY = Regex(
        "^(?:shift\\+)?(?:tab|escape|left|right|up|down|home|end|pageup|pagedown|backspace|[a-z0-9,./=\\[\\]-])$",
        RegexOption.IGNORE_CASE
    )
    private val COMMAND_KEY = Regex(
        "^(?:primary|ctrl|alt|shift)(?:\\+(?:primary|ctrl|alt|shift))?\\+(?:tab|left|right|up|down|home|end|pageup|pagedown|[a-z0-9,./=\\[\\]-])$",
        RegexOption.IGNORE_CASE
    )

    fun classifyLabel(name: String?): RiskKind? {
        if (name.isNullOrBlank()) return null
        val trimmed = FORMAT_CHARS.replace(name, "").trim()
        if (trimmed.isEmpty() || HARMLESS.matches(trimmed)) return null
        for ((kind, pattern) in LATIN_PATTERNS) {
            if (pattern.containsMatchIn(trimmed) || UNSPACED_PATTERNS[kind]?.containsMatchIn(trimmed) == true) {
                return kind
            }
        }
        return null
    }

    fun isSensitivePackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        return BANKING_AND_PAY.containsMatchIn(pkg) || TERMINALS.containsMatchIn(pkg)
    }

    private fun classifySubmit(step: ActionStep, appPackage: String?): RiskKind? {
        if (appPackage.isNullOrBlank()) return RiskKind.UNKNOWN
        if (BANKING_AND_PAY.containsMatchIn(appPackage)) return RiskKind.PAY
        if (TERMINALS.containsMatchIn(appPackage)) return RiskKind.RUN
        if (MESSENGERS.containsMatchIn(appPackage)) return RiskKind.SEND
        return if (step.effect == ActionEffect.NONE) null else RiskKind.UNKNOWN
    }

    private fun classifyKey(step: ActionStep, appPackage: String?): RiskKind? {
        val chord = step.text?.lowercase() ?: return RiskKind.UNKNOWN
        if (chord == "enter" || chord == "space") return classifySubmit(step, appPackage)
        if (chord == "shift+enter") return null
        if (chord.endsWith("+enter")) return RiskKind.SEND
        if (chord == "delete" || chord.endsWith("+delete") || chord.endsWith("+backspace")) {
            if (chord == "backspace") return null
            if (chord == "delete" && !appPackage.isNullOrBlank() && !FILES_APPS.containsMatchIn(appPackage)) {
                return null
            }
            return RiskKind.DELETE
        }
        if (chord == "primary+alt+v") return RiskKind.MOVE
        if (chord == "primary+shift+d" && !appPackage.isNullOrBlank() && MAIL_APPS.containsMatchIn(appPackage)) {
            return RiskKind.SEND
        }
        if ((appPackage.isNullOrBlank() || TERMINALS.containsMatchIn(appPackage)) &&
            Regex("^(?:primary|ctrl)\\+(?:shift\\+)?v$").matches(chord)
        ) {
            return if (appPackage != null) RiskKind.RUN else RiskKind.UNKNOWN
        }
        return if (EDITING_KEY.matches(chord) || COMMAND_KEY.matches(chord)) null else RiskKind.UNKNOWN
    }

    fun needsReview(step: ActionStep): Boolean {
        if (step.isClickLike()) return true
        if (step.action == "press") return step.text == null || !SAFE_KEY.matches(step.text)
        return step.action in setOf("record", "copy_region", "type", "dial_contact")
    }

    /**
     * Evaluates why a step could cost something, or returns null if safe under `matters` mode.
     */
    fun classify(
        step: ActionStep,
        control: ControlMap.UiControl? = null,
        appPackage: String? = null
    ): RiskKind? {
        val found = mutableListOf<RiskKind>()
        if (step.action == "record") found.add(RiskKind.RECORD)
        if (step.action == "dial_contact") found.add(RiskKind.SEND)

        // Model-declared effect can only escalate
        when (step.effect) {
            ActionEffect.PAY -> found.add(RiskKind.PAY)
            ActionEffect.DELETE -> found.add(RiskKind.DELETE)
            ActionEffect.RUN -> found.add(RiskKind.RUN)
            ActionEffect.SEND -> found.add(RiskKind.SEND)
            ActionEffect.MOVE -> found.add(RiskKind.MOVE)
            ActionEffect.AGREE -> found.add(RiskKind.AGREE)
            ActionEffect.NONE -> {}
        }

        if (step.isClickLike()) {
            val labelToCheck = control?.name ?: step.text
            val labelRisk = classifyLabel(labelToCheck)
            if (labelRisk != null) {
                found.add(labelRisk)
            } else if (!appPackage.isNullOrBlank() && BANKING_AND_PAY.containsMatchIn(appPackage)) {
                found.add(RiskKind.PAY)
            } else if (!appPackage.isNullOrBlank() && INSTALLERS.containsMatchIn(appPackage) &&
                (control == null || labelToCheck == null)
            ) {
                found.add(RiskKind.AGREE)
            } else if (control == null &&
                (labelToCheck == null || step.action == "tap_text" || step.effect != ActionEffect.NONE)
            ) {
                found.add(RiskKind.UNKNOWN)
            }
        }

        if (step.action == "press") {
            classifyKey(step, appPackage)?.let { found.add(it) }
        }

        if (step.action == "type") {
            val typed = step.text.orEmpty()
            if (SHELL_DANGER.containsMatchIn(typed)) {
                found.add(RiskKind.RUN)
            } else if (step.submit || typed.contains('\n') || typed.contains('\r')) {
                classifySubmit(step, appPackage)?.let { found.add(it) }
            }
        }

        return PRIORITY.firstOrNull { it in found }
            ?: if (RiskKind.UNKNOWN in found) RiskKind.UNKNOWN else null
    }

    fun shouldAsk(
        step: ActionStep,
        control: ControlMap.UiControl?,
        risk: RiskKind?,
        mode: ReviewMode,
        forceReview: Boolean = false
    ): Boolean {
        if (!needsReview(step) && risk == null && !forceReview) return false
        if (forceReview || control?.number != null) return true
        return when (mode) {
            ReviewMode.NEVER -> false
            ReviewMode.MATTERS -> risk != null
            ReviewMode.ALL -> true
        }
    }

    /**
     * Exact port of `needsHand` in cost.js:
     * A video or nearby speaker could say "Allow". Paying, deleting, running commands,
     * unknown risk, and unnamed taps ALWAYS require a physical tap on the approval button.
     */
    fun needsPhysicalTap(step: ActionStep, risk: RiskKind?, control: ControlMap.UiControl?): Boolean {
        return risk in setOf(RiskKind.PAY, RiskKind.DELETE, RiskKind.RUN, RiskKind.UNKNOWN) ||
            (step.isClickLike() && control == null)
    }

    /**
     * Makes invisible/control characters visible on the approval card so malicious text
     * cannot hide newlines, tabs, or zero-width characters (SECURITY.md).
     */
    fun revealHiddenChars(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '\n' -> sb.append("↵\n")
                '\r' -> sb.append("␍")
                '\t' -> sb.append("⇥")
                '\u200B', '\u200C', '\u200D', '\uFEFF' -> sb.append("[ZW]")
                else -> when {
                    Character.getType(ch) == Character.FORMAT.toInt() ->
                        sb.append("[U+${ch.code.toString(16).uppercase().padStart(4, '0')}]")
                    ch.code < 0x20 || ch.code == 0x7F ->
                        sb.append("[0x${ch.code.toString(16).uppercase()}]")
                    else -> sb.append(ch)
                }
            }
        }
        return sb.toString()
    }
}
