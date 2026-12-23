package com.nanovoice.app.keyboard.dict

/**
 * Built-in casual English / Hinglish / tech tokens that autocorrect must never overwrite.
 *
 * Mined from the 169 `autocorrect_reverted` events in the user's training export
 * (`nah`->`nau`, `obv`->`bob`, `wdym`->`army`, `gta`->`gya`, `org`->`off`, `jus`->`his`,
 * `wats`->`ways`, `gon`->`gin`, `cuz`->`cut`, `golu`->`goli`, `omgg`->`omg`, ...) plus a few
 * common chat acronyms. None of these are in `en_dict.txt` / `hinglish_dict.txt`, so without
 * this list the first use of each one gets "corrected".
 *
 * Deliberately excluded: personal names and other private tokens from the export, one-off
 * typos (e.g. `trula`, `knkws`), and contractions like `dont` / `im` that most users want
 * expanded (a single revert already protects those per user via the personal LM).
 */
object SlangAllowlist {

    val WORDS: Set<String> = setOf(
        // Casual English / chat slang from reverts
        "nah", "obv", "wdym", "jus", "wats", "wat", "dat", "gon", "cuz", "bruh", "imma", "lil",
        "forgor", "monke", "lotsa", "typa", "ofc", "tru", "aite", "hmm", "ughh", "omgg", "af",
        "lul", "fwiw", "idt", "ik", "def", "ew", "eh", "gf", "bros", "unc", "aunty", "wachu",
        "oki", "larping",
        // Common chat acronyms
        "lol", "lmao", "btw", "idk", "tbh", "imo", "ngl", "smh", "lmk", "brb", "ttyl", "wyd",
        "hbu", "omw", "rn",
        // Hinglish
        "golu", "abe", "bc", "da", "bara", "konsi", "bnayega", "daalne", "saale", "waali", "sutta",
        // Tech / work / brands
        "gta", "org", "eod", "sde", "oncall", "logout", "dj", "oled", "lcd", "ipad", "chatgpt",
        "claude", "remotion", "swiggy", "realme", "icici", "sbi", "hdfc", "upi", "otp", "fasoos",
        "maths", "pune"
    )

    fun contains(lowerWord: String): Boolean = lowerWord in WORDS
}
