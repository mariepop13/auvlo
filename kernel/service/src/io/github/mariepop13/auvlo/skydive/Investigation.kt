package io.github.mariepop13.auvlo.skydive

import org.json.JSONObject

// Local fallback for explicit typed investigations. Never parse the screen or a transcript.
private val request = Regex(
    """^(?:(?:peux-tu|pourrais-tu|svp|please|(?:can|could) you)\s+)?""" +
        """(?:investigue(?:r)?|recherche(?:r)?|enquêt(?:e|er)|compare(?:r)?|investigate|research|look into)""" +
        """\s+(?:sur\s+)?([\p{L}\p{M} -]{1,80})[?.!]?$""", RegexOption.IGNORE_CASE)
private val excluded = Regex(
    """\b(?:non|ne|pas|jamais|no|not|never|stop|puis|ensuite|then|and|et|secret|password|credentials|token|""" +
        """clé|nip|pin|passe|adresse|address|courriel|email|téléphone|phone|médical|medical|santé|health|""" +
        """bank|banque|compte|account|code|privé|private|supprime|efface|envoie|exécute|delete|send|run|open)\b""",
    RegexOption.IGNORE_CASE)

internal fun investigationMarker(message: String): String? {
    if (message.length > 160 || message.any { it.isISOControl() }) return null
    val topic = request.matchEntire(message.trim())?.groupValues?.get(1)?.trim() ?: return null
    if (topic.none { it.isLetter() } || excluded.containsMatchIn(topic)) return null
    return AutomaticMemoryAnnotation.PREFIX + JSONObject().put("kind", "task")
        .put("goal", "Research: $topic").put("progress", "Request received")
        .put("next", "Review findings with the user").toString()
}
