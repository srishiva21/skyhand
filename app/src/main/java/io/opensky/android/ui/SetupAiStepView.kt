package io.opensky.android.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import io.opensky.android.R
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.design.I18n
import io.opensky.android.providers.ConnectionTester
import io.opensky.android.providers.KeyRecognition
import io.opensky.android.providers.ProviderCatalog
import io.opensky.android.providers.ProviderId
import io.opensky.android.ui.UiKit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Step 3 of Setup Wizard: 3-card AI mode selector:
 * 1) Free & private (Ollama / local server)
 * 2) Use my cloud API key (with automatic key recognition + explicit OpenAI/DeepSeek chooser)
 * 3) Offline commands only
 */
class SetupAiStepView(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val scope: CoroutineScope,
    private val tester: ConnectionTester,
    private val onConnected: () -> Unit,
    private val onBack: () -> Unit
) {
    fun build(): LinearLayout {
        val card = UiKit.card(context)
        card.addView(UiKit.heading(context, I18n.tr("setup.ai.title")))
        card.addView(UiKit.caption(context, I18n.tr("setup.ai.lead")).apply {
            setPaddingRelative(0, context.dp(4), 0, context.dp(10))
        })

        val serverPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.VISIBLE
        }
        val keyPanel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val statusMsg = UiKit.caption(context, "", DesignTokens.Color.WARN)

        // 3 clear mode cards
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_ai_card_ollama)) {
            serverPanel.visibility = View.VISIBLE
            keyPanel.visibility = View.GONE
            statusMsg.text = ""
        })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_ai_card_key)) {
            serverPanel.visibility = View.GONE
            keyPanel.visibility = View.VISIBLE
            statusMsg.text = ""
        })
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.setup_ai_card_offline)) {
            engine.configStore.switchProvider(ProviderId.LOCAL_ONLY, ProviderId.LOCAL_ONLY.defaultModel)
            engine.syncProviderMetadata()
            onConnected()
        })

        card.addView(UiKit.divider(context))
        populateServerPanel(serverPanel, statusMsg)
        populateKeyPanel(keyPanel, statusMsg)

        card.addView(serverPanel)
        card.addView(keyPanel)
        card.addView(statusMsg)
        card.addView(UiKit.secondaryButton(context, context.getString(R.string.btn_back)) { onBack() })
        return card
    }

    private fun populateServerPanel(panel: LinearLayout, statusMsg: android.widget.TextView) {
        panel.addView(UiKit.caption(context, context.getString(R.string.ai_server_title), DesignTokens.Color.TEXT))
        val serverUrlInput = UiKit.inputField(context, context.getString(R.string.ai_server_url_hint))
        val serverKeyInput = UiKit.inputField(context, context.getString(R.string.ai_server_key_hint), isPassword = true)
        panel.addView(serverUrlInput)
        panel.addView(serverKeyInput)

        lateinit var inspectBtn: Button
        inspectBtn = UiKit.primaryButton(context, context.getString(R.string.ai_server_connect)) {
            val url = serverUrlInput.text.toString().trim()
            val sk = serverKeyInput.text.toString().trim()
            if (url.isEmpty()) {
                statusMsg.setTextColor(DesignTokens.Color.WARN)
                statusMsg.text = context.getString(R.string.ai_server_url_hint)
                return@primaryButton
            }
            inspectBtn.isEnabled = false
            inspectBtn.alpha = 0.55f
            statusMsg.setTextColor(DesignTokens.Color.ICE)
            statusMsg.text = I18n.tr("status.connecting")
            scope.launch {
                try {
                    val res = tester.inspectServer(url, sk)
                    val bestModel = res.models.firstOrNull()?.id.orEmpty()
                    engine.configStore.switchProvider(
                        provider = ProviderId.CUSTOM,
                        model = bestModel,
                        apiKey = sk.ifEmpty { null },
                        customBaseUrl = res.root
                    )
                    engine.syncProviderMetadata()
                    withContext(Dispatchers.Main) { onConnected() }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        inspectBtn.isEnabled = true
                        inspectBtn.alpha = 1f
                        statusMsg.setTextColor(DesignTokens.Color.STOP)
                        statusMsg.text = e.message ?: "Server check failed."
                    }
                }
            }
        }
        panel.addView(inspectBtn)
    }

    private fun populateKeyPanel(panel: LinearLayout, statusMsg: android.widget.TextView) {
        val detectedLabel = UiKit.caption(context, context.getString(R.string.ai_key_lead), DesignTokens.Color.ICE)
        var detectedProvider: ProviderId? = null
        var isAmbiguousKey = false
        val keyInput = UiKit.inputField(context, context.getString(R.string.ai_key_hint), isPassword = true)

        val ambiguousRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
        }
        lateinit var openAiBtn: Button
        lateinit var deepSeekBtn: Button
        fun refreshAmbiguous() {
            openAiBtn.text = if (detectedProvider == ProviderId.OPENAI) "✅ OpenAI" else "○ OpenAI"
            deepSeekBtn.text = if (detectedProvider == ProviderId.DEEPSEEK) "✅ DeepSeek" else "○ DeepSeek"
        }
        openAiBtn = UiKit.secondaryButton(context, "○ OpenAI") {
            detectedProvider = ProviderId.OPENAI
            detectedLabel.setTextColor(DesignTokens.Color.OK)
            detectedLabel.text = "OpenAI (${ProviderId.OPENAI.defaultModel})"
            refreshAmbiguous()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(6)
            }
        }
        deepSeekBtn = UiKit.secondaryButton(context, "○ DeepSeek") {
            detectedProvider = ProviderId.DEEPSEEK
            detectedLabel.setTextColor(DesignTokens.Color.OK)
            detectedLabel.text = "DeepSeek (${ProviderId.DEEPSEEK.defaultModel})"
            refreshAmbiguous()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        ambiguousRow.addView(openAiBtn)
        ambiguousRow.addView(deepSeekBtn)

        keyInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                when (val rec = ProviderCatalog.recognizeApiKey(s?.toString().orEmpty())) {
                    is KeyRecognition.Matched -> {
                        isAmbiguousKey = false
                        ambiguousRow.visibility = View.GONE
                        detectedProvider = rec.defaultProvider
                        detectedLabel.setTextColor(DesignTokens.Color.OK)
                        detectedLabel.text = "${rec.service} · ${rec.defaultProvider.defaultModel}"
                    }
                    is KeyRecognition.Ambiguous -> {
                        isAmbiguousKey = true
                        if (detectedProvider != ProviderId.OPENAI && detectedProvider != ProviderId.DEEPSEEK) {
                            detectedProvider = null
                        }
                        ambiguousRow.visibility = View.VISIBLE
                        refreshAmbiguous()
                        detectedLabel.setTextColor(DesignTokens.Color.WARN)
                        detectedLabel.text = "Starts with sk- — choose OpenAI or DeepSeek below."
                    }
                    KeyRecognition.Unknown -> {
                        isAmbiguousKey = false; ambiguousRow.visibility = View.GONE; detectedProvider = null
                        detectedLabel.setTextColor(DesignTokens.Color.WARN)
                        detectedLabel.text = "Key format not recognized."
                    }
                    KeyRecognition.TooShort -> {
                        isAmbiguousKey = false; ambiguousRow.visibility = View.GONE; detectedProvider = null
                        detectedLabel.setTextColor(DesignTokens.Color.TEXT_2)
                        detectedLabel.text = context.getString(R.string.ai_key_lead)
                    }
                }
            }
        })

        panel.addView(detectedLabel)
        panel.addView(keyInput)
        panel.addView(ambiguousRow)

        lateinit var verifyBtn: Button
        verifyBtn = UiKit.primaryButton(context, context.getString(R.string.ai_verify_save)) {
            val rawKey = keyInput.text.toString().trim()
            if (rawKey.isEmpty()) {
                statusMsg.setTextColor(DesignTokens.Color.WARN)
                statusMsg.text = context.getString(R.string.ai_key_hint)
                return@primaryButton
            }
            val chosen = detectedProvider
            if (chosen == null) {
                statusMsg.setTextColor(DesignTokens.Color.WARN)
                statusMsg.text = if (isAmbiguousKey) "Select OpenAI or DeepSeek above first."
                else "Copy the complete API key first."
                return@primaryButton
            }
            val model = chosen.defaultModel
            verifyBtn.isEnabled = false; verifyBtn.alpha = 0.55f
            statusMsg.setTextColor(DesignTokens.Color.ICE)
            statusMsg.text = I18n.tr("status.connecting")
            scope.launch {
                try {
                    tester.checkKey(chosen, model, rawKey)
                    engine.configStore.switchProvider(chosen, model, apiKey = rawKey)
                    engine.syncProviderMetadata()
                    withContext(Dispatchers.Main) { onConnected() }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        verifyBtn.isEnabled = true; verifyBtn.alpha = 1f
                        statusMsg.setTextColor(DesignTokens.Color.STOP)
                        statusMsg.text = e.message ?: "Verification failed."
                    }
                }
            }
        }
        panel.addView(verifyBtn)
    }
}
