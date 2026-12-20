package io.opensky.android.commands

/**
 * Exact port of opensky-main/app/conversation.js.
 * Recognizes explicit conversational follow-ups ("what did I just ask?", "repeat that answer")
 * so they can be answered from the last 4 turns with ZERO screen capture / image upload,
 * while ensuring any visual or action request always takes the normal screen path.
 */
object ConversationMemory {
    data class Message(val role: String, val content: String)

    private val FOLLOW_UPS = listOf(
        Regex("^(?:what|which (?:one|option|name)) did (?:i|you|we) (?:just |originally )?(?:say|ask|mean|mention|choose|pick|recommend|call|decide|discuss)\\b"),
        Regex("^what (?:was|were) (?:my|your|our) (?:last|previous|original|first) (?:answer|question|message|choice)\\b"),
        Regex("^(?:what were we (?:talking about|discussing)|do you remember what (?:i|we) (?:said|asked|discussed))\\b"),
        Regex("^(?:can you )?(?:repeat|rephrase|explain|summarize) (?:that answer|your (?:last |previous )?(?:answer|reply)|our conversation)\\b"),
        Regex("^(?:(?:no|actually|sorry)[, ]+)?(?:i (?:meant|was (?:asking|talking) about|had that backwards)|that(?:'s| is) not what i (?:meant|asked)|you misunderstood (?:me|my question))\\b"),
        Regex("^why (?:did you |do you (?:keep )?)(?:misunderstand|misread) (?:me|my question)\\b")
    )

    private val VISUAL_CUES = Regex(
        "\\b(?:screen|screenshot|display|visible|selected|highlighted|window|tab|page|link|button|dialog|menu|field|panel|cursor|icon|sidebar|error|heading|document|image|on the (?:left|right))\\b"
    )

    private val ACTION_CUES = Regex(
        "\\b(?:click|tap|press|select|open|close|launch|switch|scroll|type|copy|paste|move|drag|search|show|point|read|send|save|delete|run|play|do it|do that|try again|go to|bring up|navigate|take me|fill in)\\b"
    )

    fun buildDialogueMessages(
        text: String?,
        history: List<Message>,
        preferences: String = ""
    ): List<Message>? {
        if (text.isNullOrBlank() || history.isEmpty()) return null
        val question = text.trim().lowercase().replace('’', '\'').replace(Regex("\\s+"), " ")
        if (VISUAL_CUES.containsMatchIn(question) || ACTION_CUES.containsMatchIn(question)) return null
        if (FOLLOW_UPS.none { it.containsMatchIn(question) }) return null

        val systemPrompt = listOf(
            "Answer briefly from the conversation. Use the user's latest correction to resolve references, even if it contradicts an earlier answer. If the conversation does not say, ask for clarification. No current screen or device actions are available for this reply.",
            preferences.trim()
        ).filter { it.isNotEmpty() }.joinToString("\n")

        return buildList {
            add(Message("system", systemPrompt))
            addAll(history.takeLast(8))
            add(Message("user", text))
        }
    }
}
