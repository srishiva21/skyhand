package io.opensky.android.design

import java.util.Locale

/**
 * Multi-locale strings used by pure-Kotlin status & approval overlays (JVM unit-testable).
 */
object I18n {
    private val translations: Map<String, Map<String, String>> = mapOf(
        "en" to mapOf(
            "app.title" to "Skyhand",
            "app.subtitle" to "Control your phone by voice or text — instant local actions, your own AI, and tap-to-approve safety.",
            "status.ready" to "Ready — tap Start Skyhand",
            "status.listening" to "Listening…",
            "status.thinking" to "Thinking…",
            "status.looking" to "Looking…",
            "status.working" to "Working…",
            "status.done" to "Done",
            "status.paused" to "Paused",
            "status.stopped" to "Stopped",
            "status.connecting" to "Connecting…",
            "btn.start" to "Start Skyhand",
            "btn.stop" to "Stop",
            "btn.allow" to "Allow",
            "btn.dont_allow" to "Don’t allow",
            "btn.skip" to "Skip",
            "btn.continue" to "Continue",
            "btn.back" to "Back",
            "btn.save" to "Save",
            "setup.welcome.title" to "Your phone, hands-free",
            "setup.welcome.lead" to "Say what you want, watch it happen, and approve anything sensitive before it runs.",
            "setup.mic.title" to "Test local voice",
            "setup.mic.lead" to "Everyday commands like “Scroll down” run privately on your phone in under 1 ms.",
            "setup.ai.title" to "Pick your AI mode",
            "setup.ai.lead" to "Run free with your own Ollama server, paste an API key, or stick to offline commands.",
            "setup.access.title" to "Choose what Skyhand can access",
            "setup.access.lead" to "Turn on only what you want. You can change any permission later.",
            "setup.practice.title" to "Try three quick examples",
            "setup.ready.title" to "You’re all set",
            "ask.pay" to "Approve payment action",
            "ask.delete" to "Approve deletion",
            "ask.send" to "Approve sending",
            "ask.run" to "Approve command",
            "ask.move" to "Approve move or rename",
            "ask.agree" to "Approve agreement or install",
            "ask.record" to "Approve screen recording",
            "ask.unknown" to "Approve action",
            "ask.hand_required" to "Physical tap required to approve",
            "ask.voice_or_tap" to "Say “Allow” or tap below"
        ),
        "hi" to mapOf(
            "app.title" to "Skyhand",
            "app.subtitle" to "आवाज़ या टेक्स्ट से फ़ोन चलाएँ — तेज़ लोकल कमांड, आपका अपना AI और सुरक्षा मंज़ूरी।",
            "status.ready" to "तैयार — Skyhand शुरू करें",
            "status.listening" to "सुन रहा है…",
            "status.thinking" to "सोच रहा है…",
            "status.looking" to "स्क्रीन देख रहा है…",
            "status.working" to "काम जारी है…",
            "status.done" to "हो गया",
            "status.paused" to "रुका हुआ",
            "status.stopped" to "बंद",
            "btn.start" to "Skyhand शुरू करें",
            "btn.stop" to "रोकें",
            "btn.allow" to "अनुमति दें",
            "btn.dont_allow" to "अनुमति न दें",
            "btn.continue" to "आगे बढ़ें",
            "btn.back" to "पीछे",
            "ask.pay" to "भुगतान की पुष्टि करें",
            "ask.delete" to "हटाने की पुष्टि करें",
            "ask.send" to "भेजने की पुष्टि करें",
            "ask.hand_required" to "मंज़ूरी के लिए उंगली से टैप करें",
            "ask.voice_or_tap" to "“अनुमति दें” बोलें या नीचे टैप करें"
        ),
        "es" to mapOf(
            "app.title" to "Skyhand",
            "app.subtitle" to "Controla tu teléfono por voz o texto — comandos locales al instante, tu propia IA y aprobación segura.",
            "status.ready" to "Listo — toca Iniciar Skyhand",
            "status.listening" to "Escuchando…",
            "status.thinking" to "Pensando…",
            "status.looking" to "Mirando pantalla…",
            "status.working" to "Trabajando…",
            "status.done" to "Listo",
            "status.paused" to "En pausa",
            "status.stopped" to "Detenido",
            "btn.start" to "Iniciar Skyhand",
            "btn.stop" to "Detener",
            "btn.allow" to "Permitir",
            "btn.dont_allow" to "No permitir",
            "btn.continue" to "Continuar",
            "btn.back" to "Atrás",
            "ask.pay" to "Aprobar pago",
            "ask.delete" to "Aprobar eliminación",
            "ask.send" to "Aprobar envío",
            "ask.hand_required" to "Toque físico requerido para aprobar",
            "ask.voice_or_tap" to "Di “Permitir” o toca abajo"
        ),
        "pt" to mapOf(
            "app.title" to "Skyhand",
            "app.subtitle" to "Controle seu celular por voz ou texto — ações locais instantâneas, sua própria IA e aprovação segura.",
            "status.ready" to "Pronto — toque em Iniciar Skyhand",
            "status.listening" to "Ouvindo…",
            "status.thinking" to "Pensando…",
            "status.working" to "Executando…",
            "status.done" to "Concluído",
            "status.stopped" to "Parado",
            "btn.start" to "Iniciar Skyhand",
            "btn.stop" to "Parar",
            "btn.allow" to "Permitir",
            "btn.dont_allow" to "Não permitir",
            "btn.continue" to "Continuar",
            "btn.back" to "Voltar",
            "ask.pay" to "Aprovar pagamento",
            "ask.delete" to "Aprovar exclusão",
            "ask.send" to "Aprovar envio",
            "ask.hand_required" to "Toque físico necessário para aprovar",
            "ask.voice_or_tap" to "Diga “Permitir” ou toque abaixo"
        ),
        "id" to mapOf(
            "app.title" to "Skyhand",
            "app.subtitle" to "Kendalikan ponsel dengan suara atau teks — perintah lokal instan, AI pilihanmu, dan persetujuan aman.",
            "status.ready" to "Siap — ketuk Mulai Skyhand",
            "status.listening" to "Mendengarkan…",
            "status.thinking" to "Berpikir…",
            "status.working" to "Memproses…",
            "status.done" to "Selesai",
            "status.stopped" to "Dihentikan",
            "btn.start" to "Mulai Skyhand",
            "btn.stop" to "Berhenti",
            "btn.allow" to "Izinkan",
            "btn.dont_allow" to "Jangan izinkan",
            "btn.continue" to "Lanjutkan",
            "btn.back" to "Kembali",
            "ask.pay" to "Setujui pembayaran",
            "ask.delete" to "Setujui penghapusan",
            "ask.send" to "Setujui pengiriman",
            "ask.hand_required" to "Ketukan jari diperlukan untuk menyetujui",
            "ask.voice_or_tap" to "Ucapkan “Izinkan” atau ketuk di bawah"
        ),
        "zh-Hans" to mapOf(
            "app.title" to "Skyhand",
            "status.ready" to "就绪 — 点击启动 Skyhand",
            "status.listening" to "正在聆听…",
            "status.thinking" to "正在思考…",
            "status.looking" to "正在查看屏幕…",
            "status.working" to "正在执行…",
            "status.done" to "已完成",
            "status.paused" to "已暂停",
            "status.stopped" to "已停止",
            "status.connecting" to "正在连接…",
            "btn.start" to "启动 Skyhand",
            "btn.stop" to "停止",
            "btn.allow" to "允许",
            "btn.dont_allow" to "不允许",
            "btn.skip" to "跳过",
            "btn.continue" to "继续",
            "btn.back" to "返回",
            "btn.save" to "保存",
            "ask.pay" to "确认付款操作",
            "ask.delete" to "确认删除",
            "ask.send" to "确认发送",
            "ask.hand_required" to "需要手动点击确认",
            "ask.voice_or_tap" to "说出“允许”或点击下方按钮"
        ),
        "zh-Hant" to mapOf(
            "app.title" to "Skyhand",
            "status.ready" to "就緒 — 點擊啟動 Skyhand",
            "status.listening" to "正在聆聽…",
            "status.thinking" to "正在思考…",
            "status.looking" to "正在檢視畫面…",
            "status.working" to "正在執行…",
            "status.done" to "已完成",
            "status.paused" to "已暫停",
            "status.stopped" to "已停止",
            "status.connecting" to "正在連線…",
            "btn.start" to "啟動 Skyhand",
            "btn.stop" to "停止",
            "btn.allow" to "允許",
            "btn.dont_allow" to "不允許",
            "btn.skip" to "略過",
            "btn.continue" to "繼續",
            "btn.back" to "返回",
            "btn.save" to "儲存",
            "ask.pay" to "確認付款操作",
            "ask.delete" to "確認刪除",
            "ask.send" to "確認傳送",
            "ask.hand_required" to "需要手動點擊確認",
            "ask.voice_or_tap" to "說出「允許」或點擊下方按鈕"
        ),
        "ko" to mapOf(
            "status.ready" to "준비됨 — Skyhand 시작을 탭하세요",
            "status.listening" to "듣는 중…",
            "status.thinking" to "생각 중…",
            "status.looking" to "화면 확인 중…",
            "status.working" to "작업 중…",
            "status.done" to "완료",
            "status.paused" to "일시정지됨",
            "status.stopped" to "중지됨",
            "btn.start" to "Skyhand 시작",
            "btn.stop" to "중지",
            "btn.allow" to "허용",
            "btn.dont_allow" to "허용 안 함",
            "btn.continue" to "계속",
            "ask.pay" to "결제 작업 승인",
            "ask.delete" to "삭제 승인",
            "ask.send" to "전송 승인",
            "ask.hand_required" to "직접 탭하여 승인하세요"
        )
    )

    fun resolveLocale(tag: String?): String {
        val raw = tag?.trim().orEmpty()
        if (raw.isEmpty()) return resolveLocale(Locale.getDefault().toLanguageTag())
        val normalized = raw.replace('_', '-')
        val lower = normalized.lowercase(Locale.ROOT)
        if (lower.startsWith("zh")) {
            return when {
                lower.contains("-hans") -> "zh-Hans"
                lower.contains("-hant") -> "zh-Hant"
                lower.contains("-tw") || lower.contains("-hk") || lower.contains("-mo") -> "zh-Hant"
                else -> "zh-Hans"
            }
        }
        val base = when (val prefix = lower.substringBefore('-')) {
            "in" -> "id" // Android legacy ISO code for Indonesian
            else -> prefix
        }
        return if (translations.containsKey(base)) base else "en"
    }

    fun tr(
        key: String,
        vars: Map<String, String> = emptyMap(),
        localeTag: String? = null
    ): String {
        val lang = resolveLocale(localeTag)
        var text = translations[lang]?.get(key)
            ?: translations["en"]?.get(key)
            ?: key
        for ((k, v) in vars) {
            text = text.replace("{$k}", v)
        }
        return text
    }
}
