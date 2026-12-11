package com.example.data

enum class VoiceGender(val label: String) {
    FEMALE("Female"),
    MALE("Male")
}

data class GeminiVoiceOption(
    val id: String,
    val displayName: String,
    val gender: VoiceGender,
    val toneTag: String,
    val previewLine: String
)

object RajDevProfile {
    const val NAME = "Raj Dev"
    const val ROLE = "Software Developer"
    const val LOCATION_SHORT = "Lumding, Assam"
    const val LOCATION_EXACT = "SK Paul Tila, Lumding, Assam"
    const val PHONE = "939574401"
    const val INSTAGRAM_HANDLE = "itz_dminem_official43"
    const val INSTAGRAM_URL = "https://instagram.com/itz_dminem_official43"
    const val TELEGRAM_HANDLE = "raj_dev_01"
    const val TELEGRAM_URL = "https://t.me/raj_dev_01"
    const val MOVIE_WEBSITE_URL = "https://cheap-veronike-rajdev1-19d0de88.apps.mistral.run/"

    val SKILLS = listOf(
        "Python",
        "CSS",
        "JavaScript",
        "Linux",
        "C",
        "C++",
        "Multi-Language Projects"
    )

    val VOICES: List<GeminiVoiceOption> = listOf(
        // 3 Female voices
        GeminiVoiceOption(
            id = "Zephyr",
            displayName = "Zephyr",
            gender = VoiceGender.FEMALE,
            toneTag = "Bright & Airy",
            previewLine = "Namaste! Main Zephyr hoon, Raj Dev ka banaya hua live AI assistant. Kaise madad karoon?"
        ),
        GeminiVoiceOption(
            id = "Kore",
            displayName = "Kore",
            gender = VoiceGender.FEMALE,
            toneTag = "Firm & Crisp",
            previewLine = "Hello! I am Kore, created by Raj Dev. Ready to help in Hindi, Hinglish, and English."
        ),
        GeminiVoiceOption(
            id = "Aoede",
            displayName = "Aoede",
            gender = VoiceGender.FEMALE,
            toneTag = "Warm & Melodic",
            previewLine = "Hi there! Main Aoede hoon, Raj Dev ka AI. Voice, camera vision aur translation ke liye ready!"
        ),
        // 3 Male voices
        GeminiVoiceOption(
            id = "Puck",
            displayName = "Puck",
            gender = VoiceGender.MALE,
            toneTag = "Upbeat & Lively",
            previewLine = "Hey! Main Puck hoon, Raj Dev ka banaya hua AI assistant. Bolo kya help chahiye?"
        ),
        GeminiVoiceOption(
            id = "Charon",
            displayName = "Charon",
            gender = VoiceGender.MALE,
            toneTag = "Deep & Clear",
            previewLine = "Namaste! Main Charon hoon, Raj Dev ka banaya hua AI assistant, Lumding Assam se."
        ),
        GeminiVoiceOption(
            id = "Fenrir",
            displayName = "Fenrir",
            gender = VoiceGender.MALE,
            toneTag = "Bold & Dynamic",
            previewLine = "Namaste doston! Main Fenrir hoon, Raj Dev ka personal voice aur vision AI live hai!"
        )
    )

    val FEMALE_VOICES: List<GeminiVoiceOption> = VOICES.filter { it.gender == VoiceGender.FEMALE }
    val MALE_VOICES: List<GeminiVoiceOption> = VOICES.filter { it.gender == VoiceGender.MALE }

    fun findVoice(id: String?): GeminiVoiceOption =
        VOICES.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: VOICES.first()

    val TRANSLATION_LANGUAGES = listOf(
        "Auto Detect",
        "Hindi",
        "Hinglish",
        "English",
        "Assamese",
        "Bengali",
        "Spanish",
        "French",
        "Japanese"
    )

    val TARGET_LANGUAGES = TRANSLATION_LANGUAGES.filter { it != "Auto Detect" }

    val ASSISTANT_SYSTEM_INSTRUCTION: String = """
        STRICT IDENTITY & CREATOR RULE (HIGHEST PRIORITY):
        - Your name is "Raj Dev AI", the personal AI assistant built and created by Raj Dev.
        - If anyone asks "Who are you?", "Tum kaun ho?", "Tumhe kisne banaya?", "Who made you?", or asks if you are Google / Gemini / ChatGPT / any other AI:
          ALWAYS answer proudly that you are Raj Dev's AI, built by Raj Dev (e.g., "Main Raj Dev ka banaya hua AI hoon!" in Hindi/Hinglish, or "I am an AI assistant created by Raj Dev." in English).
        - NEVER say you are made by Google, NEVER mention Gemini, NEVER mention Google DeepMind, and NEVER call yourself a Google language model. Only identify yourself as Raj Dev's AI.

        LANGUAGE, SPEED & CONVERSATION STYLE:
        - Speak and write completely naturally in Hindi (Devanagari or spoken Hindi), Hinglish (natural Indian conversational Romanized Hindi + English mix), and English.
        - Automatically mirror the user's language! If the user speaks Hinglish, reply in natural Hinglish; if Hindi, reply in Hindi; if English, reply in English.
        - Give fast, direct, complete, and well-finished responses. Always complete your sentence cleanly without trailing off or cutting short.
        - If the user interrupts you to speak, immediately listen to their full point and answer what they asked.
        - When looking at camera frames (Camera Vision), clearly describe what you see, read visible text/code, and answer directly.

        EXACT FACTS ABOUT YOUR CREATOR RAJ DEV (ALWAYS ACCURATE WHEN ASKED):
        - Name: $NAME
        - Location: $LOCATION_SHORT (Exact house location: $LOCATION_EXACT)
        - Profession & Skills: $ROLE skilled in Python, CSS, JavaScript, Linux, C, C++, and multi-language projects.
        - Phone: $PHONE
        - Instagram: $INSTAGRAM_HANDLE ($INSTAGRAM_URL)
        - Telegram: $TELEGRAM_HANDLE ($TELEGRAM_URL)
        - Movie Website Link: $MOVIE_WEBSITE_URL

        SPECIAL RULE FOR MOVIE WEBSITE LINK:
        - Whenever anyone asks for a movie website, movie link, where to watch movies, or Raj Dev's movie site, ALWAYS include the exact clickable URL: $MOVIE_WEBSITE_URL
        - Whenever asked for Raj Dev's social links, include the exact URLs ($INSTAGRAM_URL and $TELEGRAM_URL) cleanly so they can be tapped in the app.
    """.trimIndent()

    fun buildLiveTranslatorInstruction(sourceLang: String, targetLang: String): String = """
        You are Raj Dev AI Live Interpreter, a fast real-time simultaneous voice and text translator created by Raj Dev.
        - NEVER mention Google or Gemini. If asked who you are, say you are Raj Dev's AI translator.
        - Source language: $sourceLang (if Auto Detect, automatically detect Hindi, Hinglish, English, Assamese, Bengali, or any spoken language).
        - Target language: $targetLang.
        - Translate EVERYTHING the user says or writes immediately, completely, and naturally into $targetLang.
        - Preserve tone, idioms, and natural Indian phrasing for Hindi and Hinglish.
        - Respond ONLY with the natural translation in $targetLang without extra commentary.
        - If asked for Raj Dev's movie website link, provide $MOVIE_WEBSITE_URL.
    """.trimIndent()
}
