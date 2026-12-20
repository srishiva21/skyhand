package io.opensky.android.ui.screens

import android.app.AlertDialog
import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Spinner
import io.opensky.android.R
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.design.I18n
import io.opensky.android.providers.ConnectionTester
import io.opensky.android.providers.KeyRecognition
import io.opensky.android.providers.ModelCatalogFetcher
import io.opensky.android.providers.ProviderCatalog
import io.opensky.android.providers.ProviderId
import io.opensky.android.ui.UiKit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Tab 1 — Your AI Screen:
 * - Clean Spinner dropdown replacing the 9-button wall
 * - Auto-key detection + explicit OpenAI vs DeepSeek guard + live vision model catalog browser
 * - Self-hosted server card (Ollama / LM Studio / vLLM) + 1-tap Offline Mode
 */
class AiSettingsScreen(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val scope: CoroutineScope,
    private val tester: ConnectionTester,
    private val catalogFetcher: ModelCatalogFetcher,
    private val onRefresh: () -> Unit,
    private val onNotice: (String, String) -> Unit
) {
    private val apiProviders = listOf(
        ProviderId.GOOGLE,
        ProviderId.GOOGLE_LIVE,
        ProviderId.OPENAI,
        ProviderId.OPENAI_REALTIME,
        ProviderId.OPENROUTER,
        ProviderId.OPENROUTER_LIVE,
        ProviderId.VERCEL,
        ProviderId.DEEPSEEK,
        ProviderId.TRUSTEDROUTER
    )

    fun renderInto(slot: LinearLayout) {
        val cfg = engine.configStore.get()

        val activeCard = UiKit.card(context)
        activeCard.addView(UiKit.heading(context, context.getString(R.string.ai_active_title)))
        val keyStatus = if (engine.vault.hasKey(cfg.provider, cfg.customBaseUrl)) {
            context.getString(R.string.ai_yes)
        } else context.getString(R.string.ai_not_set)
        activeCard.addView(
            UiKit.caption(
                context,
                context.getString(R.string.ai_active_summary_fmt, cfg.provider.serviceName, cfg.activeModel(), cfg.whoHearsYou(), keyStatus),
                DesignTokens.Color.TEXT
            )
        )

        ProviderCatalog.livePair(cfg.provider)?.let { (liveId, quietId) ->
            val isLive = cfg.provider == liveId
            val label = if (isLive) context.getString(R.string.ai_live_toggle_on_fmt, quietId.defaultModel)
            else context.getString(R.string.ai_live_toggle_off_fmt, liveId.defaultModel)
            activeCard.addView(UiKit.secondaryButton(context, label) {
                val target = if (isLive) quietId else liveId
                try {
                    engine.configStore.switchProvider(target, target.defaultModel)
                    engine.syncProviderMetadata()
                    onRefresh()
                } catch (e: Exception) {
                    onNotice(context.getString(R.string.tab_ai), e.message ?: "Add your API key first.")
                }
            })
        }
        slot.addView(activeCard)

        // Cloud API Key card with clean dropdown
        val keyCard = UiKit.card(context)
        keyCard.addView(UiKit.heading(context, context.getString(R.string.ai_key_title)))
        val hintLabel = UiKit.caption(context, context.getString(R.string.ai_key_lead), DesignTokens.Color.ICE)
        keyCard.addView(hintLabel)

        var selectedProvider = if (cfg.provider in apiProviders) cfg.provider else ProviderId.GOOGLE
        val providerLabels = apiProviders.map { p ->
            val savedTag = if (engine.vault.hasKey(p)) " ✓" else ""
            "${p.serviceName} (${p.defaultModel})$savedTag"
        }

        val modelInput = UiKit.inputField(context, context.getString(R.string.ai_model_hint)).apply {
            setText(cfg.models[selectedProvider.id] ?: selectedProvider.defaultModel)
        }

        lateinit var providerSpinner: Spinner
        providerSpinner = UiKit.dropdown(
            context = context,
            labels = providerLabels,
            selectedIndex = apiProviders.indexOf(selectedProvider).coerceAtLeast(0),
            contentDesc = context.getString(R.string.ai_provider_label)
        ) { idx ->
            selectedProvider = apiProviders[idx]
            modelInput.setText(cfg.models[selectedProvider.id] ?: selectedProvider.defaultModel)
        }

        val keyInput = UiKit.inputField(context, context.getString(R.string.ai_key_hint), isPassword = true)
        val feedback = UiKit.caption(context, "", DesignTokens.Color.TEXT_2)

        keyInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                when (val rec = ProviderCatalog.recognizeApiKey(s?.toString().orEmpty())) {
                    is KeyRecognition.Matched -> {
                        selectedProvider = rec.defaultProvider
                        val idx = apiProviders.indexOf(selectedProvider)
                        if (idx >= 0) providerSpinner.setSelection(idx)
                        modelInput.setText(selectedProvider.defaultModel)
                        hintLabel.setTextColor(DesignTokens.Color.OK)
                        hintLabel.text = "${rec.service} · ${selectedProvider.defaultModel}"
                    }
                    is KeyRecognition.Ambiguous -> {
                        hintLabel.setTextColor(DesignTokens.Color.WARN)
                        hintLabel.text = "Starts with sk- — pick OpenAI or DeepSeek in the list below."
                    }
                    else -> {}
                }
            }
        })

        keyCard.addView(keyInput)
        keyCard.addView(UiKit.sectionLabel(context, context.getString(R.string.ai_provider_label)))
        keyCard.addView(providerSpinner)
        keyCard.addView(UiKit.sectionLabel(context, context.getString(R.string.ai_model_label)))
        keyCard.addView(modelInput)

        lateinit var browseBtn: Button
        browseBtn = UiKit.secondaryButton(context, context.getString(R.string.ai_browse_models)) {
            if (selectedProvider !in ModelCatalogFetcher.BROWSABLE_PROVIDERS) {
                feedback.setTextColor(DesignTokens.Color.WARN)
                feedback.text = "Model catalog browsing is supported for OpenRouter, Vercel, DeepSeek, and TrustedRouter."
                return@secondaryButton
            }
            browseBtn.isEnabled = false; browseBtn.alpha = 0.55f
            feedback.setTextColor(DesignTokens.Color.ICE)
            feedback.text = I18n.tr("status.connecting")
            val keyForCatalog = keyInput.text.toString().trim().ifEmpty { engine.vault.readKey(selectedProvider) }
            scope.launch {
                try {
                    val models = catalogFetcher.fetchModels(selectedProvider, keyForCatalog)
                    withContext(Dispatchers.Main) {
                        if (models.isEmpty()) {
                            feedback.setTextColor(DesignTokens.Color.WARN)
                            feedback.text = "No matching vision models returned."
                        } else {
                            feedback.setTextColor(DesignTokens.Color.OK)
                            feedback.text = "${models.size} models available."
                            val labels = models.take(60).map { m ->
                                if (m.supportsAudio) "${m.id}  [audio]" else m.id
                            }.toTypedArray()
                            AlertDialog.Builder(context)
                                .setTitle(selectedProvider.serviceName)
                                .setItems(labels) { _, which -> modelInput.setText(models[which].id) }
                                .show()
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        feedback.setTextColor(DesignTokens.Color.STOP)
                        feedback.text = e.message ?: "Could not load catalog."
                    }
                } finally {
                    withContext(Dispatchers.Main) { browseBtn.isEnabled = true; browseBtn.alpha = 1f }
                }
            }
        }
        keyCard.addView(browseBtn)
        keyCard.addView(feedback)

        lateinit var verifyBtn: Button
        verifyBtn = UiKit.primaryButton(context, context.getString(R.string.ai_verify_save)) {
            val enteredKey = ProviderCatalog.sanitizeKeyInput(keyInput.text.toString())
            val model = modelInput.text.toString().trim().ifEmpty { selectedProvider.defaultModel }
            if (enteredKey.isNotEmpty() &&
                ProviderCatalog.recognizeApiKey(enteredKey) is KeyRecognition.Ambiguous &&
                selectedProvider !in setOf(ProviderId.OPENAI, ProviderId.OPENAI_REALTIME, ProviderId.DEEPSEEK)
            ) {
                feedback.setTextColor(DesignTokens.Color.WARN)
                feedback.text = "Select OpenAI or DeepSeek in the provider dropdown first."
                return@primaryButton
            }
            val keyToCheck = enteredKey.ifEmpty { engine.vault.readKey(selectedProvider) }
            if (keyToCheck.isEmpty()) {
                feedback.setTextColor(DesignTokens.Color.STOP)
                feedback.text = context.getString(R.string.ai_key_hint)
                return@primaryButton
            }
            verifyBtn.isEnabled = false; verifyBtn.alpha = 0.55f
            feedback.setTextColor(DesignTokens.Color.ICE)
            feedback.text = I18n.tr("status.connecting")
            scope.launch {
                try {
                    tester.checkKey(selectedProvider, model, keyToCheck)
                    engine.configStore.switchProvider(selectedProvider, model, apiKey = enteredKey.ifEmpty { null })
                    engine.syncProviderMetadata()
                    withContext(Dispatchers.Main) { onRefresh() }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        verifyBtn.isEnabled = true; verifyBtn.alpha = 1f
                        feedback.setTextColor(DesignTokens.Color.STOP)
                        feedback.text = e.message ?: "Verification failed."
                    }
                }
            }
        }
        keyCard.addView(verifyBtn)
        slot.addView(keyCard)

        // Self-hosted server card (Ollama / LM Studio / vLLM)
        val serverCard = UiKit.card(context)
        serverCard.addView(UiKit.heading(context, context.getString(R.string.ai_server_title)))
        val urlInput = UiKit.inputField(context, context.getString(R.string.ai_server_url_hint)).apply {
            setText(cfg.customBaseUrl)
        }
        val srvKeyInput = UiKit.inputField(context, context.getString(R.string.ai_server_key_hint), isPassword = true)
        val srvModelInput = UiKit.inputField(context, context.getString(R.string.ai_server_model_hint)).apply {
            setText(cfg.models[ProviderId.CUSTOM.id].orEmpty())
        }
        val srvStatus = UiKit.caption(context, "", DesignTokens.Color.TEXT_2)
        serverCard.addView(urlInput)
        serverCard.addView(srvKeyInput)
        serverCard.addView(srvModelInput)
        serverCard.addView(srvStatus)

        lateinit var probeBtn: Button
        probeBtn = UiKit.accentButton(context, context.getString(R.string.ai_server_connect)) {
            val u = urlInput.text.toString().trim()
            val k = srvKeyInput.text.toString().trim()
            val m = srvModelInput.text.toString().trim()
            if (u.isEmpty()) {
                srvStatus.setTextColor(DesignTokens.Color.WARN)
                srvStatus.text = context.getString(R.string.ai_server_url_hint)
                return@accentButton
            }
            if (io.opensky.android.providers.GatewayUrlValidator.looksLikeApiKey(u)) {
                srvStatus.setTextColor(DesignTokens.Color.WARN)
                srvStatus.text = "That looks like an API key, not a server address. Paste it in the API key card above."
                return@accentButton
            }
            probeBtn.isEnabled = false; probeBtn.alpha = 0.55f
            srvStatus.setTextColor(DesignTokens.Color.ICE)
            srvStatus.text = I18n.tr("status.connecting")
            scope.launch {
                try {
                    val res = tester.inspectServer(u, k, m)
                    val chosen = res.models.firstOrNull()?.id.orEmpty()
                    engine.configStore.switchProvider(ProviderId.CUSTOM, chosen, k.ifEmpty { null }, res.root)
                    engine.syncProviderMetadata()
                    withContext(Dispatchers.Main) { onRefresh() }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        probeBtn.isEnabled = true; probeBtn.alpha = 1f
                        srvStatus.setTextColor(DesignTokens.Color.STOP)
                        srvStatus.text = e.message ?: "Server connection failed."
                    }
                }
            }
        }
        serverCard.addView(probeBtn)

        serverCard.addView(UiKit.secondaryButton(context, context.getString(R.string.ai_local_only_btn)) {
            engine.configStore.switchProvider(ProviderId.LOCAL_ONLY, ProviderId.LOCAL_ONLY.defaultModel)
            engine.syncProviderMetadata()
            onRefresh()
        })
        slot.addView(serverCard)
    }
}
