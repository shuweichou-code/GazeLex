package com.gazelex.eink.epop

/**
 * Curated offline bank for Epop-style Grammar Sentence Building (CEFR A1–C2),
 * Listening/Shadowing practice sentences, and AI Roleplay conversation scenarios.
 * Works 100% offline and seamlessly expands to infinite exercises when Gemini API is enabled.
 */
object GrammarBank {

    data class GrammarItem(
        val id: String,
        val cefr: String,
        val topic: String,
        val chinesePrompt: String,
        val answerSentence: String,
        val explanation: String
    )

    data class ShadowingItem(
        val id: String,
        val cefr: String,
        val category: String,
        val english: String,
        val chinese: String,
        val keyWord: String
    )

    data class RoleplayScenario(
        val id: String,
        val title: String,
        val desc: String,
        val openingEnglish: String,
        val openingChinese: String,
        val starterHints: List<String>
    )

    val grammarItems: List<GrammarItem> = listOf(
        // A1 - A2
        GrammarItem(
            "g01", "A1", "現在簡單式問句",
            "你平常搭捷運去上班嗎？",
            "Do you usually take the subway to work?",
            "一般動詞問句需在句首加助動詞 Do，頻率副詞 usually 放在主詞後、原形動詞 take 之前。"
        ),
        GrammarItem(
            "g02", "A1", "There is / are 存在句",
            "這間咖啡廳附近有一間很安靜的圖書館。",
            "There is a quiet library near this cafe.",
            "表達「某地有某物」用 There is + 單數名詞，地點片語 near this cafe 置於句尾。"
        ),
        GrammarItem(
            "g03", "A1", "過去簡單式",
            "我昨天在書店買了一本很有趣的小說。",
            "I bought an interesting novel at the bookstore yesterday.",
            "時間副詞 yesterday 搭配過去式 bought；地點放時間前面（at the bookstore yesterday）。"
        ),
        GrammarItem(
            "g04", "A2", "比較級句型",
            "對眼睛來說，電子紙比手機螢幕舒服得多。",
            "E-paper is much more comfortable than a phone screen.",
            "多音節形容詞 comfortable 的比較級用 more comfortable，前面可加 much 加強程度。"
        ),
        GrammarItem(
            "g05", "A2", "現在完成式（經驗）",
            "你曾經一個人去日本自助旅行過嗎？",
            "Have you ever traveled to Japan by yourself?",
            "詢問人生經驗用「Have + 主詞 + ever + 過去分詞」，by yourself 表示「獨自一人」。"
        ),
        GrammarItem(
            "g06", "A2", "不定詞當目的",
            "她每天早起二十分鐘來背英文單字。",
            "She wakes up twenty minutes early to memorize vocabulary.",
            "表示「為了做某事」使用不定詞 to + 原形動詞（to memorize）。"
        ),
        GrammarItem(
            "g07", "A2", "花費時間句型",
            "我每天花十五分鐘用電子書閱讀英文新聞。",
            "I spend fifteen minutes reading English news every day.",
            "人當主詞表示花費時間用「spend + 時間 + V-ing」，注意後面接動名詞 reading。"
        ),
        GrammarItem(
            "g08", "A2", "too... to... 句型",
            "這本原文書對初學者來說太難了，看不懂。",
            "This book is too difficult for beginners to read.",
            "「too + 形容詞 + for 人 + to + V」表示「對某人而言太…以致於無法…」。"
        ),
        // B1
        GrammarItem(
            "g09", "B1", "現在完成進行式",
            "我已經持續練習英文聽力三個月了。",
            "I have been practicing English listening for three months.",
            "動作從過去持續到現在且仍在進行，用「have/has been + V-ing」搭配 for + 一段時間。"
        ),
        GrammarItem(
            "g10", "B1", "被動語態（完成式）",
            "這份會議報告已經寄給所有團隊成員了。",
            "The meeting report has already been sent to every member.",
            "現在完成式被動結構為「has/have + been + p.p.」，副詞 already 常放在 has 與 been 之間。"
        ),
        GrammarItem(
            "g11", "B1", "關係子句（which / that）",
            "我昨晚借的那本電子書非常實用。",
            "The e-book that I borrowed last night is very useful.",
            "關係代名詞 that 引導形容詞子句修飾先行詞 The e-book，子句內不再重複受詞 it。"
        ),
        GrammarItem(
            "g12", "B1", "間接問句語序",
            "你能告訴我這班火車幾點發車嗎？",
            "Could you tell me what time this train leaves?",
            "間接問句的疑問詞 what time 後面必須恢復「主詞 + 動詞」的直述句語序（不可倒裝）。"
        ),
        GrammarItem(
            "g13", "B1", "used to 過去習慣",
            "我以前常在睡前滑手機，但現在改看書了。",
            "I used to scroll on my phone before bed.",
            "「used to + 原形動詞」表示過去曾經習慣、但現在已不再如此的行為。"
        ),
        GrammarItem(
            "g14", "B1", "動名詞當主詞",
            "每天大聲朗讀英文能大幅改善你的發音。",
            "Reading English aloud every day can greatly improve your pronunciation.",
            "動詞片語當主詞時需改為動名詞（V-ing）開頭，視為單數概念。"
        ),
        GrammarItem(
            "g15", "B1", "although 讓步子句",
            "雖然這個單字很長，但拆解字根就很好記。",
            "Although this word is long, it is easy to remember.",
            "英文中 Although 與 but 不可同時出現在同一句，逗號後直接接主要子句即可。"
        ),
        GrammarItem(
            "g16", "B1", "使役動詞 make / let",
            "這個學習工具讓我每天都很期待複習單字。",
            "This study tool makes me look forward to daily review.",
            "使役動詞 make + 受詞 + 原形動詞（look）；片語 look forward to 後面接名詞或 V-ing。"
        ),
        // B2
        GrammarItem(
            "g17", "B2", "與現在事實相反假設語氣",
            "如果我有更多空閒時間，我就會每天讀一本英文小說。",
            "If I had more free time, I would read novels daily.",
            "第二類條件句（與現在事實相反）：If 子句用過去式 had，主要子句用 would + 原形動詞。"
        ),
        GrammarItem(
            "g18", "B2", "It is + adj. + that 虛主詞",
            "在忘記之前即時複習新單字是非常重要的。",
            "It is essential that you review new words before forgetting them.",
            "表「必要／重要」的形容詞 essential 後接 that 子句，常用原形動詞（假設法現在式）。"
        ),
        GrammarItem(
            "g19", "B2", "not only... but also... 連接詞",
            "閱讀原文書不僅能擴充字彙量，也能培養語感。",
            "Reading books not only expands vocabulary but also builds intuition.",
            "not only 與 but also 所連接的詞性必須對稱（此處皆為第三人稱單數動詞 expands / builds）。"
        ),
        GrammarItem(
            "g20", "B2", "分詞構句（原因／時間）",
            "因為覺得眼睛疲勞，她決定把螢幕換成電子紙。",
            "Feeling eye fatigue, she decided to switch to e-paper.",
            "前後子句主詞皆為 she，主動狀態的副詞子句可簡化為現在分詞 Feeling 開頭的分詞構句。"
        ),
        GrammarItem(
            "g21", "B2", "過去完成式（先後順序）",
            "當我抵達機場櫃檯時，登機手續早就已經結束了。",
            "By the time I reached the counter, check-in had already closed.",
            "「By the time + 過去式」常搭配過去完成式（had + p.p.），強調在過去某時點之前已完成。"
        ),
        GrammarItem(
            "g22", "B2", "多益商務：Despite 介系詞",
            "儘管預算有限，團隊依然準時完成了這項專案。",
            "Despite the limited budget, the team finished the project on time.",
            "Despite 是介系詞，後面直接接名詞片語（the limited budget），不可直接接完整子句。"
        ),
        GrammarItem(
            "g23", "B2", "情態助動詞完成式（推測）",
            "他今天沒來開會，一定是忘記確認行事曆了。",
            "He must have forgotten to check his calendar today.",
            "「must have + p.p.」表示對過去事件極有把握的肯定推測（「當時一定…」）。"
        ),
        GrammarItem(
            "g24", "B2", "關係副詞 where",
            "這就是我當初買下第一台電子閱讀器的那家書店。",
            "This is the bookstore where I bought my first e-reader.",
            "先行詞為地點且子句結構完整（不缺主受詞）時，用關係副詞 where（= in which）。"
        ),
        // C1 - C2
        GrammarItem(
            "g25", "C1", "否定副詞倒裝句",
            "我從未看過介面如此乾淨護眼的單字軟體。",
            "Never have I seen such a clean vocabulary app.",
            "否定副詞 Never 置於句首強調時，主要子句必須部分倒裝（助動詞 have 移至主詞 I 之前）。"
        ),
        GrammarItem(
            "g26", "C1", "與過去事實相反假設語氣",
            "如果我早點開始用間隔重複法，考試就不會那麼吃力了。",
            "If I had started earlier, the exam would have been easier.",
            "第三類條件句：If 子句用 had + p.p.，主要子句用 would have + p.p. 表達對過去的假設。"
        ),
        GrammarItem(
            "g27", "C1", "No sooner... than... 倒裝",
            "我才剛打開書本，就忍不住一口氣讀了三章。",
            "No sooner had I opened the book than I read three chapters.",
            "「No sooner + had + S + p.p. + than + 過去式」表示「一…就…」，注意搭配 than 而非 when。"
        ),
        GrammarItem(
            "g28", "C1", "強調句 It is... that...",
            "正是每天十分鐘的累積，徹底改變了她的英文能力。",
            "It was ten minutes a day that transformed her English skills.",
            "分裂強調句「It is/was + 被強調部分 + that + 其餘句子」，用來突顯真正的主因。"
        ),
        GrammarItem(
            "g29", "C1", "With 附帶狀況分詞片語",
            "隨著越來越多免費資源出現，自學外語變得前所未有地容易。",
            "With more free resources emerging, self-study has become easier than ever.",
            "「With + 名詞 + V-ing / p.p.」可精簡表達伴隨原因或背景條件，常見於學術與新聞寫作。"
        ),
        GrammarItem(
            "g30", "C2", "省略 If 的假設倒裝",
            "若非這份詳細的錯題筆記，我可能會再次犯同樣的錯。",
            "Had it not been for these notes, I might have erred again.",
            "與過去事實相反的 If it had not been for... 可省略 if 並將 Had 提前形成高級書面倒裝。"
        )
    )

    val shadowingItems: List<ShadowingItem> = listOf(
        ShadowingItem("s01", "A1", "日常打招呼", "Could I have a cup of iced latte to go, please?", "請問可以給我一杯外帶冰拿鐵嗎？", "latte"),
        ShadowingItem("s02", "A1", "日常生活", "I usually read for twenty minutes before going to sleep.", "我通常睡前會閱讀二十分鐘。", "usually"),
        ShadowingItem("s03", "A2", "旅遊機場", "Excuse me, could you tell me where the boarding gate is?", "不好意思，請問登機門在哪裡？", "boarding"),
        ShadowingItem("s04", "A2", "餐廳點餐", "Do you have any vegetarian options on today's menu?", "請問今天的菜單上有素食選項嗎？", "vegetarian"),
        ShadowingItem("s05", "B1", "職場溝通", "Let's double check the schedule before sending the final email.", "寄出最終信件前，我們先再確認一次時程吧。", "schedule"),
        ShadowingItem("s06", "B1", "學習方法", "Consistent daily practice matters much more than cramming overnight.", "每天持續練習比熬夜臨時抱佛腳重要得多。", "consistent"),
        ShadowingItem("s07", "B1", "科技閱讀", "Reading on an e-ink screen feels just like reading real paper.", "在電子紙螢幕上閱讀感覺就像在看真正的紙本書。", "screen"),
        ShadowingItem("s08", "B2", "商務簡報", "We need a pragmatic strategy to alleviate the team's workload.", "我們需要一個務實的策略來減輕團隊的工作負擔。", "pragmatic"),
        ShadowingItem("s09", "B2", "意見表達", "From my perspective, active recall is the fastest way to remember words.", "以我的觀點來看，主動回憶是記住單字最快的方法。", "perspective"),
        ShadowingItem("s10", "B2", "問題解決", "There seems to be a slight discrepancy in the quarterly report.", "這份季度報告裡似乎有一點點數字出入。", "discrepancy"),
        ShadowingItem("s11", "C1", "深度討論", "Good translators capture every subtle cultural nuance in the original text.", "優秀的譯者能精準捕捉原文中每個細微的文化差異。", "nuance"),
        ShadowingItem("s12", "C1", "學術表達", "Empirical studies consistently confirm the power of spaced repetition.", "實證研究一致證實了間隔重複記憶法的威力。", "empirical")
    )

    val roleplayScenarios: List<RoleplayScenario> = listOf(
        RoleplayScenario(
            id = "cafe",
            title = "☕ 咖啡廳點餐",
            desc = "在海外咖啡廳點飲料、客製甜度冰塊與結帳",
            openingEnglish = "Hi there! Welcome to Ink & Bean Cafe. What can I get started for you today?",
            openingChinese = "哈囉！歡迎來到 Ink & Bean 咖啡廳。請問今天想點些什麼呢？",
            starterHints = listOf(
                "Hi, I'd like a medium iced latte with oat milk, please.",
                "Could you recommend your most popular drink?"
            )
        ),
        RoleplayScenario(
            id = "travel",
            title = "✈️ 機場與飯店旅遊",
            desc = "機場報到、海關詢問、飯店入住與詢問交通",
            openingEnglish = "Good afternoon! Welcome to the Grand Horizon Hotel. Do you have a reservation with us?",
            openingChinese = "午安！歡迎來到 Grand Horizon 飯店。請問您有訂房嗎？",
            starterHints = listOf(
                "Yes, I booked a quiet room for three nights under my name.",
                "Hi, I'm checking in. Is early check-in available?"
            )
        ),
        RoleplayScenario(
            id = "business",
            title = "💼 商務會議與面試",
            desc = "自我介紹、討論專案進度、提出建議與協商時程",
            openingEnglish = "Thanks for joining the meeting today. Could you briefly walk me through your recent project update?",
            openingChinese = "感謝今天參加會議。可以簡短說明一下您最近的專案進度嗎？",
            starterHints = listOf(
                "Sure! We finished the core prototype ahead of schedule.",
                "We're mostly on track, though we need feedback on one key detail."
            )
        ),
        RoleplayScenario(
            id = "shopping",
            title = "🛍️ 購物與退換貨",
            desc = "詢問尺寸顏色、比價、要求換貨或退稅",
            openingEnglish = "Hello! Let me know if you're looking for anything specific or need another size.",
            openingChinese = "您好！如果在找特定商品或需要其他尺寸，隨時告訴我喔。",
            starterHints = listOf(
                "Thanks! Do you have this jacket in a slightly larger size?",
                "I bought this yesterday, and I'd like to exchange it if possible."
            )
        ),
        RoleplayScenario(
            id = "bookclub",
            title = "📖 英文讀書會聊聊",
            desc = "分享你最近在電子書閱讀器上讀的書、作者風格與心得",
            openingEnglish = "Hey! I saw you reading on your e-reader earlier. What book are you into right now?",
            openingChinese = "嗨！剛看到你在用電子書閱讀器看書，最近在讀哪一本呢？",
            starterHints = listOf(
                "I'm reading a sci-fi novel and trying to learn new vocabulary along the way.",
                "It's a non-fiction book about building better daily habits."
            )
        ),
        RoleplayScenario(
            id = "freetalk",
            title = "🗣️ 日常閒聊・週末與生活",
            desc = "無主題限制，輕鬆聊生活、興趣、旅遊或台灣美食",
            openingEnglish = "Hey! How has your week been going so far? Anything fun planned for the weekend?",
            openingChinese = "嗨！這週過得還好嗎？週末有安排什麼有趣的活動嗎？",
            starterHints = listOf(
                "It's been busy, so I'm looking forward to relaxing with a good book.",
                "Pretty good! I've been practicing English for twenty minutes every day."
            )
        ),
        RoleplayScenario(
            id = "workplace_smalltalk",
            title = "🤝 職場破冰與跨國協商",
            desc = "開會前閒聊、委婉提出不同意見、協商截止日與資源",
            openingEnglish = "Good morning! Before we dive into the timeline, how did the client call go yesterday?",
            openingChinese = "早安！在進入時程討論之前，昨天的客戶電話會議還順利嗎？",
            starterHints = listOf(
                "It went well overall, though they asked if we could adjust the delivery date.",
                "Pretty smoothly! I'd like to align on our priorities for this week."
            )
        ),
        RoleplayScenario(
            id = "ielts_speaking",
            title = "🎓 雅思／多益口說實戰模擬",
            desc = "模擬考官提問、追問細節與觀點延伸，並即時優化用字",
            openingEnglish = "Hello! Let's start with a warm-up question: What is a daily habit that has made a big difference in your life?",
            openingChinese = "你好！我們先從熱身題開始：有什麼日常習慣對你的生活帶來很大的改變？",
            starterHints = listOf(
                "Reading on my e-reader for twenty minutes every night helps me unwind.",
                "I'd say setting aside time each morning to review English makes a real difference."
            )
        )
    )

    fun createCustomScenario(topic: String): RoleplayScenario {
        val clean = topic.trim().ifBlank { "自由英文對話" }
        return RoleplayScenario(
            id = "custom_${System.currentTimeMillis()}",
            title = "✏️ 自訂：$clean",
            desc = "自訂情境話題：$clean（自然多輪對話，練習將今日目標單字造句講出來）",
            openingEnglish = "Hi! I'd love to talk with you about \"$clean\". To kick things off, what's on your mind about it?",
            openingChinese = "嗨！很開心跟你聊「$clean」。我們先開始吧，關於這個話題你現在有什麼想法呢？",
            starterHints = listOf(
                "Sure! Let me share my thoughts on this topic.",
                "Actually, I've been thinking about this recently."
            )
        )
    }

    fun grammarItemsForCefr(cefr: String): List<GrammarItem> {
        val order = listOf("A1", "A2", "B1", "B2", "C1", "C2")
        val targetIdx = order.indexOf(cefr).takeIf { it >= 0 } ?: 2
        return grammarItems.sortedBy { item ->
            val idx = order.indexOf(item.cefr).takeIf { it >= 0 } ?: 2
            kotlin.math.abs(idx - targetIdx)
        }
    }
}
