package com.smartremind.agent

/**
 * Pure (Android-free, unit-tested) choice of the language the assistant answers in.
 *
 * Why it's in code and not just a prompt sentence: on 2026-10-07 an English message ("remove italian
 * lessons only for tomorrow") got a Bulgarian answer — the app UI, the clock line and the reminder
 * titles were Bulgarian and the model followed them. Now the app itself looks at the user's latest
 * message, names its language explicitly, and the prompt line is a fact, not a hint.
 *
 * - A forced language (Settings → Assistant replies in) always wins.
 * - Otherwise (Auto): the language of the user's LATEST message. Cyrillic is told apart as Bulgarian
 *   or Russian by letters/words only one of them uses; Latin script is named as English unless it
 *   clearly isn't (then the model is told to mirror that language).
 * - A message too short to tell ("ok", "5", "да") inherits the previous message's language, then the
 *   app language.
 */
object ReplyLanguage {

    const val ENGLISH = "English"
    const val BULGARIAN = "Bulgarian"
    const val RUSSIAN = "Russian"

    /** Language of the user's own words, or null when it can't be told (too short, digits, emoji). */
    fun detect(rawText: String): String? {
        val text = stripStamp(rawText).lowercase()
        val cyr = text.count { it in 'Ѐ'..'ӿ' }
        val lat = text.count { it in 'a'..'z' }
        if (cyr + lat < MIN_LETTERS) return null
        if (lat > cyr) return if (looksNonEnglishLatin(text)) OTHER_LATIN else ENGLISH
        return cyrillic(text)
    }

    /** Marker for a Latin-script message that isn't English (Italian, German…): mirror it. */
    const val OTHER_LATIN = "the same language as the user's latest message"

    /**
     * The REPLY LANGUAGE line for the system prompt.
     * @param forced the language set in Settings, or null for Auto.
     * @param userMessages the user's messages in this conversation, oldest first.
     * @param appLanguage the app's UI language (last-resort fallback).
     */
    fun directive(forced: String?, userMessages: List<String>, appLanguage: String): String {
        val keep = "Keep tool arguments, dates, tag names and reminder titles exactly as they are — translate only what you say to the user."
        if (forced != null) {
            return "REPLY LANGUAGE: $forced. The user chose this in Settings: ALWAYS answer in $forced, whatever " +
                "language they write in, and whatever language earlier messages, notes, titles or the app use. $keep"
        }
        val latest = userMessages.lastOrNull()
        val fromLatest = latest?.let(::detect)
        val lang = fromLatest
            ?: userMessages.dropLast(1).asReversed().firstNotNullOfOrNull(::detect)
            ?: appLanguage
        val why = if (fromLatest != null) "the user's latest message is written in it" else "the latest message is too short to tell, so keep the conversation's language"
        if (lang == OTHER_LATIN) {
            return "REPLY LANGUAGE: answer in exactly the language of the user's latest message (it is in Latin script, " +
                "so NOT Bulgarian or Russian), even if earlier messages, notes, titles or the app are in another language. $keep"
        }
        return "REPLY LANGUAGE: $lang — $why. Your answer MUST be in $lang, even if earlier messages, app notes, " +
            "reminder titles or the app's own language are different. If the user asks you to switch language, switch. $keep"
    }

    // --- internals ---

    private const val MIN_LETTERS = 3

    /** Drops the app's "[sent: …]" stamp so only the user's own words are looked at. */
    fun stripStamp(text: String): String = text.replace(Regex("""^\s*\[sent:[^\]]*]\s*"""), "")

    private fun cyrillic(text: String): String {
        // Letters only one of the two languages uses.
        if (text.any { it == 'ы' || it == 'э' || it == 'ё' }) return RUSSIAN
        val words = Regex("""[Ѐ-ӿ]+""").findAll(text).map { it.value }.toList()
        var bg = 0
        var ru = 0
        for (w in words) {
            if (w in BG_WORDS) bg += 2
            if (w in RU_WORDS) ru += 2
            if ('ъ' in w && !w.endsWith("ъ")) bg += 2 // BG uses ъ as a vowel inside words; RU almost never
            if (w.endsWith("ът") || w.endsWith("ят") || w.endsWith("ия")) bg++
            if (w.endsWith("ть") || w.endsWith("ться") || w.endsWith("ого") || w.endsWith("ий")) ru++
        }
        return if (ru > bg) RUSSIAN else BULGARIAN
    }

    private val BG_WORDS = setOf(
        "ще", "утре", "днес", "вдругиден", "моля", "напомни", "махни", "премахни", "само", "какво", "кога",
        "сутрин", "вечер", "седмица", "следващата", "следващия", "понеделник", "вторник", "сряда", "четвъртък",
        "петък", "събота", "неделя", "часа", "нещо", "искам", "трябва", "благодаря", "добре", "този", "тази",
        "това", "тези", "няма", "дали", "със", "във", "пак", "сега", "още", "път", "пъти", "урок", "уроци",
    )
    private val RU_WORDS = setOf(
        "завтра", "сегодня", "послезавтра", "пожалуйста", "напомнить", "удали", "убери", "только", "что",
        "когда", "утром", "вечером", "неделя", "следующей", "следующий", "понедельник", "вторник", "среда",
        "четверг", "пятница", "суббота", "воскресенье", "часов", "нужно", "надо", "хочу", "спасибо", "хорошо",
        "этот", "эта", "это", "эти", "нет", "сейчас", "ещё", "еще", "раз", "урок", "уроки", "через", "минут",
    )

    /** A few very common words of other Latin-script languages (Italian, German, Spanish, French). */
    private fun looksNonEnglishLatin(text: String): Boolean {
        val words = Regex("""[a-zà-ÿ]+""").findAll(text).map { it.value }.toList()
        if (words.isEmpty()) return false
        val en = words.count { it in EN_WORDS }
        val other = words.count { it in OTHER_WORDS }
        return other > en && other >= 2
    }

    private val EN_WORDS = setOf(
        "the", "a", "an", "to", "for", "me", "my", "remind", "remove", "only", "tomorrow", "today", "and", "at",
        "in", "on", "of", "is", "it", "please", "next", "week", "every", "day", "days", "skip", "cancel", "set",
    )
    private val OTHER_WORDS = setOf(
        "il", "lo", "la", "di", "che", "per", "domani", "oggi", "ricordami", "der", "die", "das", "und", "morgen",
        "heute", "bitte", "el", "los", "las", "mañana", "hoy", "recuérdame", "le", "les", "des", "demain",
        "aujourd", "rappelle", "moi", "pour", "et",
    )
}
