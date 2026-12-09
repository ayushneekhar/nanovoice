package com.nanovoice.app.ime.panels

/**
 * Fast, offline, pure-Kotlin emoji catalog with:
 * 1. Categorized emoji browsing ([categories])
 * 2. Instant keyword / synonym / shortcode search ([search]) across English & Hinglish terms
 * 3. High-precision contextual emoji recommendations ([recommendForWord] / [recommendForContext])
 *    for the top suggestion bar.
 */
object EmojiCatalog {

    data class Category(
        val id: String,
        val icon: String,
        val emojis: List<String>
    )

    data class EmojiEntry(
        val emoji: String,
        val name: String,
        val keywords: List<String>,
        val categoryId: String
    )

    private fun e(cat: String, emoji: String, name: String, vararg kw: String): EmojiEntry =
        EmojiEntry(emoji = emoji, name = name, keywords = kw.toList(), categoryId = cat)

    val entries: List<EmojiEntry> = listOf(
        // --- Smileys & Emotion ---
        e("smileys", "😀", "grinning face", "grin", "happy", "smile", "joy", "khush"),
        e("smileys", "😃", "grinning big eyes", "happy", "smile", "yay", "excited"),
        e("smileys", "😄", "grinning smiling eyes", "happy", "smile", "glad", "laugh"),
        e("smileys", "😁", "beaming grin", "grin", "cheese", "teeth", "smile"),
        e("smileys", "😆", "grinning squinting", "haha", "hehe", "laugh", "xd", "lol"),
        e("smileys", "😅", "grinning sweat", "phew", "nervous", "awkward", "relief", "whew"),
        e("smileys", "🤣", "rofl", "rofl", "lmao", "lmfao", "lol", "laugh", "hahaha", "hilarious", "hasi"),
        e("smileys", "😂", "tears of joy", "lol", "lmao", "laugh", "laughing", "haha", "funny", "hilarious", "hasi", "has"),
        e("smileys", "🙂", "slightly smiling", "smile", "ok", "fine", "polite"),
        e("smileys", "🙃", "upside down", "sarcasm", "sarcastic", "silly", "ironic"),
        e("smileys", "😉", "wink", "wink", "flirt", "joke", "cheeky"),
        e("smileys", "😊", "blushing smile", "happy", "smile", "blush", "cute", "sweet", "khush", "warm"),
        e("smileys", "😇", "angel halo", "angel", "innocent", "bless", "good"),
        e("smileys", "🥰", "smiling hearts", "love", "adore", "cute", "crush", "pyar", "pyaar", "aww"),
        e("smileys", "😍", "heart eyes", "love", "crush", "gorgeous", "amazing", "pyar", "pyaar", "wow"),
        e("smileys", "🤩", "star struck", "wow", "excited", "star", "amazing", "awesome"),
        e("smileys", "😘", "blowing kiss", "kiss", "love", "mwah", "flirt", "xoxo"),
        e("smileys", "😗", "kissing", "kiss", "whistle"),
        e("smileys", "😚", "kissing closed eyes", "kiss", "blush"),
        e("smileys", "😋", "yum", "yum", "yummy", "delicious", "tasty", "food", "hungry"),
        e("smileys", "😛", "tongue out", "tongue", "playful", "tease", "bleh"),
        e("smileys", "😜", "winking tongue", "crazy", "silly", "playful", "wink", "masti"),
        e("smileys", "🤪", "zany face", "crazy", "wild", "goofy", "pagal", "weird"),
        e("smileys", "😝", "squinting tongue", "gross", "playful", "eww", "bleh"),
        e("smileys", "🤑", "money mouth", "money", "rich", "cash", "paisa", "paise", "dollar"),
        e("smileys", "🤗", "hugging face", "hug", "hugs", "warm", "welcome", "care"),
        e("smileys", "🤭", "hand over mouth", "oops", "giggle", "hehe", "shy", "whoops"),
        e("smileys", "🤫", "shushing", "shh", "quiet", "secret", "silent", "chup"),
        e("smileys", "🤔", "thinking", "think", "thinking", "hmm", "hmmm", "wonder", "confused", "soch"),
        e("smileys", "🤐", "zipper mouth", "quiet", "secret", "mute", "zip", "chup"),
        e("smileys", "🤨", "raised eyebrow", "sus", "suspicious", "doubt", "really", "hmm", "skeptical"),
        e("smileys", "😐", "neutral face", "meh", "blank", "deadpan", "bruh", "seriously"),
        e("smileys", "😑", "expressionless", "annoyed", "bruh", "done", "blank", "unimpressed"),
        e("smileys", "😶", "no mouth", "speechless", "silent", "awkward", "blank"),
        e("smileys", "😏", "smirk", "smirk", "smug", "flirt", "sly", "hehe"),
        e("smileys", "😒", "unamused", "annoyed", "meh", "bored", "ugh", "whatever"),
        e("smileys", "🙄", "eye roll", "eyeroll", "annoyed", "ugh", "whatever", "seriously", "bored"),
        e("smileys", "😬", "grimacing", "awkward", "yikes", "oof", "cringe", "nervous"),
        e("smileys", "🤥", "lying face", "lie", "liar", "cap", "jhoot", "pinocchio"),
        e("smileys", "😌", "relieved", "relief", "calm", "peace", "peaceful", "relaxed", "chill", "sukoon"),
        e("smileys", "😔", "pensive", "sad", "sorry", "disappointed", "down", "udas", "dukhi"),
        e("smileys", "😪", "sleepy", "sleepy", "tired", "drowsy", "neend"),
        e("smileys", "🤤", "drooling", "drool", "yummy", "hungry", "delicious", "want"),
        e("smileys", "😴", "sleeping", "sleep", "sleeping", "sleepy", "tired", "nap", "bed", "goodnight", "gn", "neend", "soja", "sone"),
        e("smileys", "😷", "medical mask", "sick", "mask", "ill", "flu", "covid", "bimar"),
        e("smileys", "🤒", "thermometer", "sick", "fever", "ill", "unwell", "bimar", "bukhar"),
        e("smileys", "🤕", "head bandage", "hurt", "injured", "ouch", "pain", "dard"),
        e("smileys", "🤢", "nauseated", "gross", "sick", "ew", "eww", "disgusting", "vomit"),
        e("smileys", "🥵", "hot face", "hot", "sweat", "heat", "spicy", "garmi"),
        e("smileys", "🥶", "cold face", "cold", "freezing", "freeze", "winter", "chilly", "thand", "thandi"),
        e("smileys", "🥴", "woozy", "dizzy", "drunk", "weird", "tired"),
        e("smileys", "😵", "knocked out", "dizzy", "dead", "shocked", "woah"),
        e("smileys", "🤯", "exploding head", "mindblown", "mind", "shocked", "woah", "insane", "crazy", "wtf"),
        e("smileys", "🤠", "cowboy", "cowboy", "yeehaw", "howdy"),
        e("smileys", "🥳", "partying face", "party", "celebrate", "birthday", "bday", "congrats", "congratulations", "yay", "woohoo", "mubarak"),
        e("smileys", "😎", "sunglasses", "cool", "chill", "swag", "boss", "awesome", "dope", "mast"),
        e("smileys", "🤓", "nerd face", "nerd", "geek", "smart", "study", "glasses"),
        e("smileys", "🧐", "monocle", "inspect", "curious", "hmm", "fancy", "detective"),
        e("smileys", "😕", "confused", "confused", "unsure", "meh", "huh"),
        e("smileys", "😟", "worried", "worried", "anxious", "concern", "nervous"),
        e("smileys", "🙁", "slightly frowning", "sad", "frown", "upset"),
        e("smileys", "😮", "open mouth", "wow", "surprised", "oh", "omg", "whoa"),
        e("smileys", "😯", "hushed", "surprised", "whoa", "wow"),
        e("smileys", "😲", "astonished", "shocked", "omg", "wow", "surprised"),
        e("smileys", "😳", "flushed", "embarrassed", "shy", "blush", "shocked", "oops"),
        e("smileys", "🥺", "pleading face", "please", "pls", "plz", "puppy", "cute", "sad", "sorry", "aww"),
        e("smileys", "😦", "frowning open mouth", "shocked", "oh", "sad"),
        e("smileys", "😧", "anguished", "worried", "oh", "anxious"),
        e("smileys", "😨", "fearful", "scared", "fear", "afraid", "dar"),
        e("smileys", "😰", "anxious sweat", "anxious", "nervous", "stress", "stressed", "scared"),
        e("smileys", "😥", "sad relieved", "sad", "phew", "disappointed"),
        e("smileys", "😢", "crying face", "sad", "cry", "tear", "tears", "hurt", "upset", "sorry", "dukhi", "udas"),
        e("smileys", "😭", "loudly crying", "cry", "sob", "crying", "sobbing", "tears", "sad", "rona", "ro", "dead", "lmao"),
        e("smileys", "😱", "screaming fear", "scared", "omg", "scream", "shocked", "horror", "wtf"),
        e("smileys", "😖", "confounded", "frustrated", "ugh", "annoyed"),
        e("smileys", "😣", "persevering", "struggle", "frustrated", "pain"),
        e("smileys", "😞", "disappointed", "sad", "disappointed", "sorry", "down"),
        e("smileys", "😓", "downcast sweat", "tired", "stress", "phew", "hard"),
        e("smileys", "😩", "weary", "tired", "ugh", "exhausted", "whine", "thak"),
        e("smileys", "😫", "tired face", "tired", "exhausted", "ugh", "done"),
        e("smileys", "🥱", "yawning", "yawn", "bored", "sleepy", "tired", "neend"),
        e("smileys", "😤", "steam from nose", "mad", "angry", "huff", "frustrated", "proud", "gussa"),
        e("smileys", "😡", "enraged face", "angry", "mad", "rage", "furious", "pissed", "gussa"),
        e("smileys", "😠", "angry face", "angry", "mad", "annoyed", "upset", "gussa"),
        e("smileys", "🤬", "swearing", "angry", "curse", "swear", "mad", "furious", "wtf", "gussa"),
        e("smileys", "😈", "smiling devil", "devil", "evil", "naughty", "mischief", "shaitan"),
        e("smileys", "💀", "skull", "skull", "dead", "ded", "rip", "dying", "lmao", "skeleton", "mar"),
        e("smileys", "🤡", "clown", "clown", "joke", "joker", "fool", "silly"),
        e("smileys", "💩", "poop", "poop", "shit", "crap", "turd"),
        e("smileys", "👻", "ghost", "ghost", "boo", "spooky", "halloween", "bhoot"),

        // --- Gestures & People ---
        e("gestures", "👍", "thumbs up", "thumbs", "yes", "ok", "okay", "good", "nice", "great", "approve", "agree", "like", "done", "theek", "thik", "badhiya", "sahi"),
        e("gestures", "👎", "thumbs down", "no", "bad", "dislike", "nope", "disagree", "boo"),
        e("gestures", "👌", "ok hand", "ok", "okay", "okey", "perfect", "nice", "fine", "superb", "mast", "theek"),
        e("gestures", "🤌", "pinched fingers", "italian", "chef", "perfect", "kya", "why"),
        e("gestures", "🤏", "pinching hand", "tiny", "small", "little", "bit", "thoda"),
        e("gestures", "✌️", "victory peace", "peace", "victory", "chill", "bye", "two"),
        e("gestures", "🤞", "crossed fingers", "luck", "hope", "hopefully", "wish", "fingers"),
        e("gestures", "🤟", "love you gesture", "love", "rock", "ily"),
        e("gestures", "🤘", "rock on", "rock", "metal", "party", "cool"),
        e("gestures", "🤙", "call me", "call", "chill", "shaka", "bro", "hang"),
        e("gestures", "👈", "point left", "left", "point", "back"),
        e("gestures", "👉", "point right", "right", "point", "next", "this"),
        e("gestures", "👆", "point up", "up", "above", "this"),
        e("gestures", "👇", "point down", "down", "below"),
        e("gestures", "☝️", "index up", "one", "wait", "actually", "idea"),
        e("gestures", "✋", "raised hand", "stop", "wait", "hi", "highfive", "ruk"),
        e("gestures", "🤚", "back of hand", "stop", "hand"),
        e("gestures", "🖐️", "hand splayed", "five", "stop", "hi", "wave"),
        e("gestures", "🖖", "vulcan salute", "spock", "trek", "live"),
        e("gestures", "👋", "waving hand", "wave", "hi", "hello", "hey", "bye", "goodbye", "tata", "alvida"),
        e("gestures", "💪", "flexed biceps", "muscle", "strong", "gym", "workout", "power", "fit", "flex"),
        e("gestures", "🙏", "folded hands", "pray", "thanks", "thank", "please", "pls", "plz", "namaste", "shukriya", "dhanyawad", "bless", "grateful", "sorry"),
        e("gestures", "🤝", "handshake", "deal", "agree", "bro", "bhai", "friend", "partner", "shake", "done"),
        e("gestures", "👏", "clapping hands", "clap", "applause", "bravo", "congrats", "wah", "waah", "shabash", "well"),
        e("gestures", "🙌", "raising hands", "yay", "celebrate", "hooray", "praise", "woohoo", "awesome"),
        e("gestures", "👐", "open hands", "hug", "open", "jazz"),
        e("gestures", "🤲", "palms up", "pray", "dua", "please"),
        e("gestures", "🫶", "heart hands", "love", "heart", "appreciate", "thanks", "aww", "pyar"),
        e("gestures", "✍️", "writing hand", "write", "writing", "note", "notes", "sign"),
        e("gestures", "💅", "nail polish", "slay", "sassy", "fabulous", "nails"),
        e("gestures", "🤳", "selfie", "selfie", "photo", "phone"),
        e("gestures", "👀", "eyes", "eyes", "look", "looking", "see", "watch", "stare", "sus", "peek", "dekh"),
        e("gestures", "👁️", "eye", "eye", "see", "watch"),
        e("gestures", "🧠", "brain", "brain", "smart", "think", "idea", "iq", "dimag"),
        e("gestures", "🗣️", "speaking head", "speak", "talk", "shout", "voice", "bol"),
        e("gestures", "👤", "silhouette", "person", "user", "profile"),
        e("gestures", "👥", "silhouettes", "people", "group", "team", "friends"),
        e("gestures", "🫂", "people hugging", "hug", "hugs", "comfort", "support"),
        e("gestures", "🤦", "facepalm", "facepalm", "ugh", "dumb", "mistake", "bruh", "smh"),
        e("gestures", "🤷", "shrug", "shrug", "idk", "dunno", "whatever", "maybe", "pata"),
        e("gestures", "🙋", "raising hand", "me", "question", "volunteer", "hi"),
        e("gestures", "🙆", "ok gesture", "ok", "yes"),
        e("gestures", "🙅", "no gesture", "no", "nope", "stop", "nahi"),
        e("gestures", "🙇", "bowing", "sorry", "bow", "respect", "thanks"),
        e("gestures", "🫡", "saluting face", "salute", "respect", "sir", "aye", "yes", "roger", "boss"),
        e("gestures", "🏃", "running", "run", "running", "fast", "hurry", "rush", "bhaag"),
        e("gestures", "💃", "dancing", "dance", "dancing", "party", "vibe", "nach"),

        // --- Hearts & Symbols ---
        e("hearts", "❤️", "red heart", "heart", "love", "luv", "like", "pyar", "pyaar", "dil", "ishq"),
        e("hearts", "🧡", "orange heart", "heart", "orange", "love"),
        e("hearts", "💛", "yellow heart", "heart", "yellow", "friend", "love"),
        e("hearts", "💚", "green heart", "heart", "green", "love"),
        e("hearts", "💙", "blue heart", "heart", "blue", "love"),
        e("hearts", "💜", "purple heart", "heart", "purple", "love"),
        e("hearts", "🖤", "black heart", "heart", "black", "dark", "love"),
        e("hearts", "🤍", "white heart", "heart", "white", "pure", "love"),
        e("hearts", "🤎", "brown heart", "heart", "brown", "love"),
        e("hearts", "💔", "broken heart", "broken", "heartbreak", "sad", "hurt", "cry", "tut"),
        e("hearts", "❤️‍🔥", "heart on fire", "passion", "fire", "love", "heart", "hot"),
        e("hearts", "❣️", "heart exclamation", "heart", "love"),
        e("hearts", "💕", "two hearts", "hearts", "love", "cute"),
        e("hearts", "💞", "revolving hearts", "hearts", "love"),
        e("hearts", "💓", "beating heart", "heart", "love", "heartbeat"),
        e("hearts", "💗", "growing heart", "heart", "love"),
        e("hearts", "💖", "sparkling heart", "heart", "love", "sparkle"),
        e("hearts", "💘", "heart arrow", "cupid", "love", "crush"),
        e("hearts", "💝", "heart ribbon", "gift", "love", "valentine"),
        e("hearts", "✨", "sparkles", "sparkle", "sparkles", "magic", "shine", "clean", "new", "special", "aesthetic"),
        e("hearts", "🔥", "fire", "fire", "lit", "hot", "flame", "burn", "awesome", "sick", "dope", "aag", "insane"),
        e("hearts", "💯", "hundred points", "100", "hundred", "real", "facts", "fax", "true", "perfect", "agree", "bilkul"),
        e("hearts", "⭐", "star", "star", "favorite", "best", "rate"),
        e("hearts", "🌟", "glowing star", "star", "shine", "bright", "super"),
        e("hearts", "💫", "dizzy star", "star", "magic", "dizzy"),
        e("hearts", "⚡", "high voltage", "lightning", "fast", "electric", "power", "energy", "zap", "flash"),
        e("hearts", "💥", "collision", "boom", "explode", "bang", "crash", "impact"),
        e("hearts", "💢", "anger symbol", "angry", "mad", "annoyed"),
        e("hearts", "💦", "sweat droplets", "sweat", "water", "wet", "splash", "paani"),
        e("hearts", "💨", "dashing away", "fast", "wind", "run", "zoom", "gone"),
        e("hearts", "🎉", "party popper", "party", "celebrate", "congrats", "congratulations", "tada", "yay", "woohoo", "mubarak"),
        e("hearts", "🎊", "confetti ball", "party", "confetti", "celebrate"),
        e("hearts", "🎈", "balloon", "balloon", "birthday", "party"),
        e("hearts", "🎁", "wrapped gift", "gift", "present", "birthday", "surprise", "box"),
        e("hearts", "🏆", "trophy", "trophy", "win", "winner", "champion", "award", "goat", "jeet"),
        e("hearts", "🥇", "gold medal", "gold", "first", "win", "winner", "medal", "best"),
        e("hearts", "🎯", "bullseye", "target", "goal", "accurate", "spot", "exact", "focus"),
        e("hearts", "🎵", "musical note", "music", "song", "vibe", "tune", "gaana"),
        e("hearts", "🎶", "musical notes", "music", "song", "sing", "vibe", "gaana"),
        e("hearts", "🚀", "rocket", "rocket", "launch", "ship", "fast", "moon", "boost", "space"),

        // --- Animals & Nature ---
        e("animals", "🐶", "dog face", "dog", "puppy", "doggo", "pup", "pet", "kutta"),
        e("animals", "🐱", "cat face", "cat", "kitty", "kitten", "meow", "pet", "billi"),
        e("animals", "🐭", "mouse", "mouse", "rat", "chuha"),
        e("animals", "🐹", "hamster", "hamster", "cute", "pet"),
        e("animals", "🐰", "rabbit", "rabbit", "bunny", "cute"),
        e("animals", "🦊", "fox", "fox", "clever"),
        e("animals", "🐻", "bear", "bear", "teddy", "hug"),
        e("animals", "🐼", "panda", "panda", "cute", "bear"),
        e("animals", "🐨", "koala", "koala", "cute"),
        e("animals", "🐯", "tiger", "tiger", "sher", "wild"),
        e("animals", "🦁", "lion", "lion", "king", "sher"),
        e("animals", "🐮", "cow", "cow", "moo"),
        e("animals", "🐷", "pig", "pig", "oink"),
        e("animals", "🐸", "frog", "frog", "pepe", "ribbit"),
        e("animals", "🐵", "monkey", "monkey", "bandar"),
        e("animals", "🙈", "see no evil", "monkey", "shy", "oops", "hide", "embarrassed"),
        e("animals", "🙉", "hear no evil", "monkey", "ignore"),
        e("animals", "🙊", "speak no evil", "monkey", "oops", "secret"),
        e("animals", "🐔", "chicken", "chicken", "hen", "bird"),
        e("animals", "🐧", "penguin", "penguin", "linux", "cold"),
        e("animals", "🐦", "bird", "bird", "tweet", "fly"),
        e("animals", "🦅", "eagle", "eagle", "bird", "freedom"),
        e("animals", "🦉", "owl", "owl", "night", "wise"),
        e("animals", "🐺", "wolf", "wolf", "alpha"),
        e("animals", "🦄", "unicorn", "unicorn", "magic", "rare"),
        e("animals", "🐝", "honeybee", "bee", "busy", "buzz"),
        e("animals", "🦋", "butterfly", "butterfly", "pretty", "nature"),
        e("animals", "🐢", "turtle", "turtle", "slow"),
        e("animals", "🐍", "snake", "snake", "python", "saanp"),
        e("animals", "🐙", "octopus", "octopus", "sea"),
        e("animals", "🐬", "dolphin", "dolphin", "ocean"),
        e("animals", "🐳", "whale", "whale", "docker", "ocean"),
        e("animals", "🌸", "cherry blossom", "flower", "pink", "spring", "pretty", "phool"),
        e("animals", "🌹", "rose", "rose", "flower", "love", "romance", "gulab"),
        e("animals", "🌻", "sunflower", "flower", "sun", "happy"),
        e("animals", "🌺", "hibiscus", "flower", "tropical"),
        e("animals", "🍀", "four leaf clover", "luck", "lucky", "green", "clover"),
        e("animals", "🌿", "herb", "plant", "leaf", "green", "nature"),
        e("animals", "🌴", "palm tree", "beach", "vacation", "tropical", "summer"),
        e("animals", "🌵", "cactus", "cactus", "desert", "plant"),

        // --- Food & Drink ---
        e("food", "🍕", "pizza", "pizza", "food", "slice", "hungry", "eat", "dinner", "khana"),
        e("food", "🍔", "hamburger", "burger", "food", "hungry", "eat", "lunch"),
        e("food", "🍟", "french fries", "fries", "chips", "snack", "food"),
        e("food", "🌭", "hot dog", "hotdog", "food"),
        e("food", "🥪", "sandwich", "sandwich", "lunch", "food"),
        e("food", "🌮", "taco", "taco", "mexican", "food"),
        e("food", "🌯", "burrito", "burrito", "wrap", "roll", "food"),
        e("food", "🥗", "salad", "salad", "healthy", "food", "diet"),
        e("food", "🍜", "noodles", "noodles", "ramen", "maggi", "soup", "food"),
        e("food", "🍝", "spaghetti", "pasta", "spaghetti", "food"),
        e("food", "🍛", "curry rice", "curry", "rice", "biryani", "food", "khana", "dinner"),
        e("food", "🍣", "sushi", "sushi", "japanese", "food"),
        e("food", "🍱", "bento box", "bento", "lunch", "food"),
        e("food", "🥟", "dumpling", "dumpling", "momo", "momos", "food"),
        e("food", "🍚", "cooked rice", "rice", "chawal", "food"),
        e("food", "🍞", "bread", "bread", "toast", "roti"),
        e("food", "🥐", "croissant", "croissant", "breakfast", "bakery"),
        e("food", "🥞", "pancakes", "pancake", "pancakes", "breakfast"),
        e("food", "🧇", "waffle", "waffle", "breakfast"),
        e("food", "🧀", "cheese", "cheese", "paneer", "food"),
        e("food", "🍗", "poultry leg", "chicken", "meat", "food", "dinner"),
        e("food", "🍖", "meat on bone", "meat", "bbq", "food"),
        e("food", "🥩", "steak", "steak", "meat", "beef"),
        e("food", "🥚", "egg", "egg", "eggs", "breakfast", "anda"),
        e("food", "🍰", "shortcake", "cake", "dessert", "sweet", "pastry", "mithai"),
        e("food", "🎂", "birthday cake", "birthday", "bday", "cake", "celebrate", "party"),
        e("food", "🧁", "cupcake", "cupcake", "sweet", "dessert"),
        e("food", "🍪", "cookie", "cookie", "biscuit", "snack", "sweet"),
        e("food", "🍫", "chocolate", "chocolate", "sweet", "candy"),
        e("food", "🍩", "donut", "donut", "doughnut", "sweet"),
        e("food", "🍦", "ice cream", "icecream", "ice", "cream", "sweet", "dessert"),
        e("food", "🍨", "ice cream bowl", "icecream", "dessert", "sweet"),
        e("food", "☕", "coffee", "coffee", "cafe", "espresso", "latte", "morning", "brew", "caffeine", "subah"),
        e("food", "🍵", "tea", "tea", "chai", "matcha", "green", "drink"),
        e("food", "🧋", "bubble tea", "boba", "tea", "drink"),
        e("food", "🥤", "cup with straw", "drink", "soda", "juice", "cold"),
        e("food", "🍺", "beer mug", "beer", "drink", "pub", "bar", "daaru", "party"),
        e("food", "🍻", "clinking beer mugs", "cheers", "beer", "drinks", "party", "celebrate"),
        e("food", "🥂", "clinking glasses", "cheers", "champagne", "celebrate", "toast", "party"),
        e("food", "🍷", "wine glass", "wine", "drink", "dinner"),
        e("food", "🍎", "red apple", "apple", "fruit", "healthy"),
        e("food", "🍌", "banana", "banana", "fruit"),
        e("food", "🍇", "grapes", "grapes", "fruit"),
        e("food", "🍓", "strawberry", "strawberry", "berry", "fruit"),
        e("food", "🥭", "mango", "mango", "aam", "fruit"),
        e("food", "🍉", "watermelon", "watermelon", "summer", "fruit"),
        e("food", "🍑", "peach", "peach", "fruit"),
        e("food", "🥑", "avocado", "avocado", "healthy", "guac"),

        // --- Travel, Places & Weather ---
        e("travel", "✈️", "airplane", "plane", "flight", "travel", "trip", "fly", "airport", "vacation"),
        e("travel", "🚗", "car", "car", "drive", "driving", "road", "gaadi", "commute"),
        e("travel", "🚕", "taxi", "taxi", "cab", "uber", "ola"),
        e("travel", "🚌", "bus", "bus", "transit"),
        e("travel", "🚇", "metro", "metro", "subway", "train"),
        e("travel", "🚆", "train", "train", "rail", "travel"),
        e("travel", "🛵", "scooter", "scooter", "scooty", "bike", "ride"),
        e("travel", "🚲", "bicycle", "bike", "cycle", "bicycle"),
        e("travel", "🛸", "flying saucer", "ufo", "alien", "space"),
        e("travel", "⛵", "sailboat", "boat", "sail", "sea"),
        e("travel", "🚢", "ship", "ship", "cruise", "boat"),
        e("travel", "🏠", "house", "home", "house", "ghar", "wfh"),
        e("travel", "🏢", "office building", "office", "work", "building", "company"),
        e("travel", "🏥", "hospital", "hospital", "doctor", "medical"),
        e("travel", "🏫", "school", "school", "college", "class", "study"),
        e("travel", "🏨", "hotel", "hotel", "stay", "travel"),
        e("travel", "🏪", "store", "store", "shop", "market", "dukaan"),
        e("travel", "🏖️", "beach", "beach", "vacation", "holiday", "goa", "sea", "summer"),
        e("travel", "🏔️", "snow mountain", "mountain", "mountains", "trek", "hills", "trip"),
        e("travel", "⛰️", "mountain", "mountain", "hike", "hill"),
        e("travel", "🏕️", "camping", "camp", "camping", "tent", "outdoor"),
        e("travel", "🗺️", "world map", "map", "travel", "location"),
        e("travel", "🧭", "compass", "compass", "direction", "navigate"),
        e("travel", "🌍", "earth europe africa", "earth", "world", "globe", "planet"),
        e("travel", "🌎", "earth americas", "earth", "world", "globe"),
        e("travel", "🌏", "earth asia", "earth", "world", "globe", "india"),
        e("travel", "☀️", "sun", "sun", "sunny", "morning", "bright", "summer", "hot", "dhoop"),
        e("travel", "🌤️", "sun behind cloud", "weather", "cloudy", "sun"),
        e("travel", "⛅", "partly cloudy", "cloud", "cloudy", "weather"),
        e("travel", "🌧️", "rain cloud", "rain", "raining", "rainy", "weather", "barish", "monsoon"),
        e("travel", "⛈️", "thunderstorm", "storm", "thunder", "rain", "lightning"),
        e("travel", "❄️", "snowflake", "snow", "cold", "winter", "freeze", "ice"),
        e("travel", "🌈", "rainbow", "rainbow", "colorful", "pride", "happy"),
        e("travel", "🌙", "crescent moon", "moon", "night", "goodnight", "gn", "raat", "chand"),
        e("travel", "🌅", "sunrise", "sunrise", "morning", "gm", "subah"),
        e("travel", "🌇", "sunset", "sunset", "evening", "shaam"),
        e("travel", "🌃", "night city", "night", "city", "raat"),
        e("travel", "🕰️", "clock", "clock", "time", "late", "wait", "schedule", "waqt"),

        // --- Objects & Symbols ---
        e("objects", "💻", "laptop", "laptop", "computer", "work", "code", "coding", "dev", "tech", "kaam"),
        e("objects", "🖥️", "desktop", "desktop", "pc", "monitor", "computer"),
        e("objects", "📱", "mobile phone", "phone", "mobile", "call", "text", "android", "app"),
        e("objects", "⌨️", "keyboard", "keyboard", "type", "typing"),
        e("objects", "🖱️", "mouse", "mouse", "click", "pc"),
        e("objects", "🎧", "headphones", "headphones", "music", "audio", "podcast", "listen"),
        e("objects", "🎤", "microphone", "mic", "voice", "sing", "record", "dictation"),
        e("objects", "📷", "camera", "camera", "photo", "pic", "picture", "click"),
        e("objects", "🎥", "movie camera", "video", "movie", "film", "record"),
        e("objects", "📺", "television", "tv", "show", "watch", "netflix"),
        e("objects", "🔋", "battery", "battery", "charge", "power", "low"),
        e("objects", "🔌", "electric plug", "plug", "charger", "charge", "power"),
        e("objects", "💡", "light bulb", "idea", "light", "bright", "tip", "bulb", "smart"),
        e("objects", "🔦", "flashlight", "torch", "flashlight", "light"),
        e("objects", "🕯️", "candle", "candle", "light", "peace"),
        e("objects", "📚", "books", "books", "study", "read", "reading", "exam", "padhai"),
        e("objects", "📖", "open book", "book", "read", "study"),
        e("objects", "📝", "memo", "note", "notes", "write", "list", "todo", "task"),
        e("objects", "✏️", "pencil", "edit", "write", "draw", "pencil"),
        e("objects", "📌", "pushpin", "pin", "pinned", "location", "important"),
        e("objects", "📎", "paperclip", "attach", "attachment", "file"),
        e("objects", "📅", "calendar", "calendar", "date", "schedule", "meeting", "event", "plan"),
        e("objects", "📊", "bar chart", "chart", "data", "stats", "report", "analytics"),
        e("objects", "📈", "chart increasing", "growth", "stocks", "up", "profit", "stonks", "trending"),
        e("objects", "💼", "briefcase", "work", "job", "office", "business", "meeting"),
        e("objects", "💰", "money bag", "money", "cash", "rich", "salary", "paisa", "paise", "paid"),
        e("objects", "💳", "credit card", "card", "pay", "payment", "buy", "shopping"),
        e("objects", "🧾", "receipt", "bill", "receipt", "invoice"),
        e("objects", "🔒", "locked", "lock", "locked", "private", "secure", "password", "security"),
        e("objects", "🔓", "unlocked", "unlock", "open"),
        e("objects", "🔑", "key", "key", "password", "secret", "important", "access"),
        e("objects", "🛠️", "hammer and wrench", "fix", "build", "tools", "debug", "repair", "dev"),
        e("objects", "⚙️", "gear", "settings", "config", "gear", "system"),
        e("objects", "🧲", "magnet", "magnet", "attract"),
        e("objects", "🧪", "test tube", "test", "experiment", "science", "lab"),
        e("objects", "💊", "pill", "medicine", "pill", "sick", "dawai", "health"),
        e("objects", "📦", "package", "package", "delivery", "order", "box", "ship"),
        e("objects", "📬", "mailbox", "mail", "email", "inbox", "message"),
        e("objects", "✅", "check mark", "check", "done", "yes", "tick", "correct", "verified", "approved", "fixed", "complete", "sahi"),
        e("objects", "❌", "cross mark", "no", "wrong", "cancel", "error", "fail", "cross", "nahi", "galat"),
        e("objects", "⚠️", "warning", "warning", "alert", "careful", "danger", "caution", "bug"),
        e("objects", "❓", "question mark", "question", "what", "why", "huh", "confused", "kya"),
        e("objects", "❗", "exclamation mark", "important", "alert", "urgent", "wow"),
        e("objects", "➕", "plus", "plus", "add", "more"),
        e("objects", "➖", "minus", "minus", "remove", "less"),
        e("objects", "➡️", "right arrow", "next", "arrow", "right", "forward"),
        e("objects", "⬅️", "left arrow", "back", "arrow", "left"),
        e("objects", "🔄", "counterclockwise arrows", "refresh", "reload", "sync", "update", "repeat")
    )

    private val categoryMeta: List<Pair<String, String>> = listOf(
        "smileys" to "😀",
        "gestures" to "👍",
        "hearts" to "❤️",
        "animals" to "🐶",
        "food" to "🍕",
        "travel" to "✈️",
        "objects" to "💻"
    )

    val categories: List<Category> by lazy {
        val grouped = entries.groupBy { it.categoryId }
        categoryMeta.map { (id, icon) ->
            Category(
                id = id,
                icon = icon,
                emojis = grouped[id].orEmpty().map { it.emoji }
            )
        }
    }

    /** Popular quick-pick emojis shown when Emoji Search opens with an empty query. */
    val popularEmojis: List<String> = listOf(
        "😂", "😭", "❤️", "🔥", "💀", "🙏", "👍", "👀",
        "😊", "🥰", "🤣", "😍", "✨", "🎉", "👌", "😎",
        "💯", "🫶", "🤔", "😢", "🥳", "✅", "🚀", "☕"
    )

    /**
     * High-precision word -> emoji index for contextual top-bar suggestions.
     * Deliberately excludes generic grammar words so the emoji pill only appears
     * when a word strongly conveys an emotion, reaction, or concrete object.
     */
    private val contextualKeywordMap: Map<String, String> = mapOf(
        // Emotions & reactions
        "fire" to "🔥", "lit" to "🔥", "aag" to "🔥",
        "cry" to "😭", "crying" to "😭", "sob" to "😭", "sobbing" to "😭", "rona" to "😭",
        "lol" to "😂", "lmao" to "😂", "lmfao" to "🤣", "rofl" to "🤣", "haha" to "😂", "hahaha" to "😂", "laugh" to "😂", "laughing" to "😂", "funny" to "😂",
        "love" to "❤️", "heart" to "❤️", "luv" to "❤️", "pyar" to "❤️", "pyaar" to "❤️", "dil" to "❤️",
        "heartbreak" to "💔", "broken" to "💔",
        "ok" to "👌", "okay" to "👌", "okey" to "👌", "perfect" to "👌", "mast" to "👌",
        "thumbs" to "👍", "nice" to "👍", "great" to "👍", "awesome" to "👍", "badhiya" to "👍",
        "thanks" to "🙏", "thank" to "🙏", "please" to "🙏", "pls" to "🙏", "plz" to "🙏", "pray" to "🙏", "namaste" to "🙏", "shukriya" to "🙏", "dhanyawad" to "🙏",
        "sad" to "😢", "upset" to "😢", "sorry" to "😔", "dukhi" to "😢", "udas" to "😔",
        "happy" to "😊", "smile" to "😊", "glad" to "😊", "khush" to "😊", "yay" to "🎉",
        "party" to "🥳", "celebrate" to "🎉", "birthday" to "🎂", "bday" to "🎂", "congrats" to "🎉", "congratulations" to "🎉", "mubarak" to "🥳",
        "skull" to "💀", "dead" to "💀", "ded" to "💀", "rip" to "💀", "dying" to "💀",
        "angry" to "😡", "mad" to "😡", "furious" to "😡", "rage" to "😡", "gussa" to "😡",
        "cool" to "😎", "chill" to "😎", "swag" to "😎", "dope" to "😎",
        "clap" to "👏", "applause" to "👏", "bravo" to "👏", "wah" to "👏", "waah" to "👏", "shabash" to "👏",
        "eyes" to "👀", "sus" to "👀", "stare" to "👀",
        "100" to "💯", "hundred" to "💯", "facts" to "💯", "fax" to "💯", "bilkul" to "💯",
        "sleep" to "😴", "sleepy" to "😴", "tired" to "😴", "nap" to "😴", "goodnight" to "😴", "gn" to "😴", "neend" to "😴", "soja" to "😴",
        "hug" to "🤗", "hugs" to "🤗",
        "kiss" to "😘", "mwah" to "😘",
        "wink" to "😉",
        "wow" to "🤩", "omg" to "😱", "mindblown" to "🤯", "shocked" to "😱",
        "think" to "🤔", "thinking" to "🤔", "hmm" to "🤔", "hmmm" to "🤔", "soch" to "🤔",
        "scared" to "😨", "fear" to "😨", "spooky" to "👻", "ghost" to "👻",
        "sick" to "🤒", "fever" to "🤒", "bimar" to "🤒",
        "cold" to "🥶", "freezing" to "🥶", "thand" to "🥶", "thandi" to "🥶",
        "hot" to "🥵", "garmi" to "🥵",
        "salute" to "🫡", "respect" to "🫡",
        "facepalm" to "🤦", "smh" to "🤦", "shrug" to "🤷", "idk" to "🤷",
        "clown" to "🤡", "poop" to "💩",
        "hi" to "👋", "hello" to "👋", "hey" to "👋", "bye" to "👋", "goodbye" to "👋", "wave" to "👋", "tata" to "👋",
        "bro" to "🤝", "bhai" to "🤝", "deal" to "🤝",
        "gym" to "💪", "workout" to "💪", "strong" to "💪", "muscle" to "💪",
        "dance" to "💃", "dancing" to "💃",

        // Animals
        "cat" to "🐱", "kitty" to "🐱", "kitten" to "🐱", "meow" to "🐱", "billi" to "🐱",
        "dog" to "🐶", "puppy" to "🐶", "doggo" to "🐶",
        "bear" to "🐻", "panda" to "🐼", "lion" to "🦁", "tiger" to "🐯", "monkey" to "🐵",
        "snake" to "🐍", "unicorn" to "🦄", "butterfly" to "🦋",

        // Food & drink
        "pizza" to "🍕", "burger" to "🍔", "fries" to "🍟", "taco" to "🌮", "pasta" to "🍝",
        "noodles" to "🍜", "ramen" to "🍜", "maggi" to "🍜", "sushi" to "🍣", "biryani" to "🍛",
        "momos" to "🥟", "momo" to "🥟", "cake" to "🍰", "cookie" to "🍪", "chocolate" to "🍫",
        "donut" to "🍩", "icecream" to "🍦", "mango" to "🥭", "hungry" to "🍕", "khana" to "🍛",
        "coffee" to "☕", "espresso" to "☕", "latte" to "☕", "cafe" to "☕",
        "tea" to "🍵", "chai" to "🍵", "boba" to "🧋",
        "beer" to "🍺", "cheers" to "🍻", "wine" to "🍷", "daaru" to "🍺",

        // Objects, work, travel & weather
        "check" to "✅", "done" to "✅", "verified" to "✅", "fixed" to "✅", "tick" to "✅", "sahi" to "✅",
        "wrong" to "❌", "error" to "❌", "fail" to "❌", "galat" to "❌",
        "warning" to "⚠️", "alert" to "⚠️", "danger" to "⚠️",
        "rocket" to "🚀", "launch" to "🚀", "ship" to "🚀",
        "sparkle" to "✨", "sparkles" to "✨", "magic" to "✨", "star" to "⭐",
        "trophy" to "🏆", "winner" to "🏆", "champion" to "🏆", "jeet" to "🏆",
        "gift" to "🎁", "present" to "🎁", "surprise" to "🎁",
        "money" to "💰", "cash" to "💰", "rich" to "💰", "salary" to "💰", "paisa" to "💰", "paise" to "💰",
        "laptop" to "💻", "coding" to "💻", "code" to "💻", "computer" to "💻",
        "phone" to "📱", "call" to "📱", "camera" to "📷", "photo" to "📷",
        "music" to "🎵", "song" to "🎵", "gaana" to "🎵", "headphones" to "🎧", "mic" to "🎤",
        "idea" to "💡", "books" to "📚", "study" to "📚", "padhai" to "📚",
        "calendar" to "📅", "meeting" to "📅", "lock" to "🔒", "key" to "🔑",
        "flight" to "✈️", "plane" to "✈️", "travel" to "✈️", "trip" to "✈️",
        "car" to "🚗", "drive" to "🚗", "gaadi" to "🚗",
        "home" to "🏠", "house" to "🏠", "ghar" to "🏠",
        "beach" to "🏖️", "mountain" to "🏔️", "mountains" to "🏔️",
        "sun" to "☀️", "sunny" to "☀️", "morning" to "☀️", "subah" to "☀️",
        "rain" to "🌧️", "raining" to "🌧️", "rainy" to "🌧️", "barish" to "🌧️",
        "snow" to "❄️", "rainbow" to "🌈", "moon" to "🌙", "night" to "🌙", "raat" to "🌙",
        "flower" to "🌸", "rose" to "🌹", "lucky" to "🍀", "luck" to "🤞",
        "fast" to "⚡", "lightning" to "⚡", "boom" to "💥", "target" to "🎯", "goal" to "🎯"
    )

    /**
     * Searches emojis by name, shortcode, and English/Hinglish keywords.
     * Ranks exact keyword matches first, then keyword prefix matches, then substring/name matches.
     */
    fun search(query: String, limit: Int = 40): List<String> {
        val cleaned = query.trim().lowercase()
        if (cleaned.isEmpty()) return emptyList()

        val tokens = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()

        val scored = ArrayList<Pair<String, Int>>(32)
        val seen = HashSet<String>(64)

        // Check direct contextual map first so primary icon for e.g. "cry", "fire", "lol", "skull" ranks #1!
        val primaryDirect = contextualKeywordMap[cleaned]
        if (primaryDirect != null && seen.add(primaryDirect)) {
            scored.add(primaryDirect to 1000)
        }

        for (entry in entries) {
            var totalScore = 0
            var matchedAll = true
            for (tok in tokens) {
                val tokScore = scoreEntryForToken(entry, tok)
                if (tokScore <= 0) {
                    matchedAll = false
                    break
                }
                totalScore += tokScore
            }
            if (matchedAll && totalScore > 0) {
                if (seen.add(entry.emoji)) {
                    scored.add(entry.emoji to totalScore)
                }
            }
        }

        scored.sortByDescending { it.second }
        return scored.take(limit).map { it.first }
    }

    private fun scoreEntryForToken(entry: EmojiEntry, token: String): Int {
        var best = 0
        for (kw in entry.keywords) {
            when {
                kw == token -> return 300
                kw.startsWith(token) -> if (best < 200) best = 200
                token.length >= 3 && kw.contains(token) -> if (best < 110) best = 110
            }
        }
        val nameWords = entry.name.split(' ')
        for (nw in nameWords) {
            when {
                nw == token -> if (best < 240) best = 240
                nw.startsWith(token) -> if (best < 160) best = 160
                token.length >= 3 && nw.contains(token) -> if (best < 90) best = 90
            }
        }
        if (best == 0 && token.length >= 3 && entry.name.contains(token)) {
            best = 70
        }
        return best
    }

    /**
     * Returns a single high-confidence emoji recommendation for [word], or null if no strong match.
     */
    fun recommendForWord(word: String?): String? {
        if (word.isNullOrBlank()) return null
        val cleaned = word.trim().lowercase().trimEnd('.', ',', '!', '?', ':', ';', '\'', '"')
        if (cleaned.isEmpty()) return null
        return contextualKeywordMap[cleaned]
    }

    /**
     * Resolves the best contextual emoji recommendation for the current suggestion bar state:
     * - While typing a word: checks the raw composing word, then its center correction/completion
     * - Between words (composing empty): checks the immediately preceding committed word
     */
    fun recommendForContext(
        composingWord: String?,
        centerSuggestion: String? = null,
        previousWord: String? = null
    ): String? {
        if (!composingWord.isNullOrBlank()) {
            recommendForWord(composingWord)?.let { return it }
            if (!centerSuggestion.isNullOrBlank()) {
                recommendForWord(centerSuggestion)?.let { return it }
            }
            return null
        }
        return recommendForWord(previousWord)
    }
}
