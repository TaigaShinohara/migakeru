package com.taigashinohara.migakeru

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** One polish item. [pillar] is one of KARADA / MITAME / KOKORO. */
data class Item(val id: String, val pillar: String, val label: String) {
    companion object {
        const val KARADA = "からだ"
        const val MITAME = "みため"
        const val KOKORO = "こころ"
    }
}

object MigakeruLogic {

    /** Base pool: available from day one. */
    val POOL: List<Item> = listOf(
        Item("kintore", Item.KARADA, "筋トレに行く"),
        Item("walk", Item.KARADA, "歩く（目安 8,000歩）"),
        Item("protein", Item.KARADA, "たんぱく質を1品足す"),
        Item("bath", Item.KARADA, "湯船につかる"),
        Item("sleep_prep", Item.KARADA, "早めに寝る支度をする"),
        Item("nails", Item.MITAME, "爪を整える"),
        Item("skin", Item.MITAME, "肌を保湿する"),
        Item("hair", Item.MITAME, "髪を整える"),
        Item("posture", Item.MITAME, "姿勢を正して歩く"),
        Item("clothes", Item.MITAME, "明日の服を1着選んでおく"),
        Item("meditation", Item.KOKORO, "瞑想 10分"),
        Item("journal", Item.KOKORO, "ジャーナルを1行書く"),
        Item("phone_off", Item.KOKORO, "スマホを置いて30分"),
        Item("decide", Item.KOKORO, "決めたことを1つやり切る"),
        // v0.6.0 re-review fix: こころ was the only 4-item pillar and its
        // rotation collapsed first under the rest model — now 5 like the
        // others, so all three pillars carry the same width.
        Item("music", Item.KOKORO, "好きな曲を1曲聴く"),
    )

    /**
     * Reserve pool (v0.6.0, UX review U2): one reserve item of the same
     * pillar unlocks each time an item graduates, so the active pool is
     * replenished instead of only shrinking. Reserves join in list order.
     */
    val RESERVE: List<Item> = listOf(
        Item("stretch", Item.KARADA, "ストレッチをする"),
        Item("stairs", Item.KARADA, "階段を使う"),
        Item("neckroll", Item.KARADA, "肩と首を回す"),
        Item("brow", Item.MITAME, "眉を整える"),
        Item("shoes", Item.MITAME, "靴を手入れする"),
        Item("scent", Item.MITAME, "香りをひと吹き"),
        Item("breath", Item.KOKORO, "深呼吸を3回"),
        Item("sky", Item.KOKORO, "空を見上げる"),
        Item("thanks", Item.KOKORO, "ありがとうを伝える"),
    )

    /**
     * v0.9.0: the catalog doubles (user's request) — 24 more challenges,
     * 8 per pillar, appended after the original 24 so existing order
     * (and any set built from it) is untouched.
     */
    val EXTRA: List<Item> = listOf(
        Item("squat", Item.KARADA, "スクワット10回"),
        Item("pushup", Item.KARADA, "腕立て5回"),
        Item("plank", Item.KARADA, "プランク30秒"),
        Item("radio", Item.KARADA, "ラジオ体操をする"),
        Item("water", Item.KARADA, "水をコップ1杯飲む"),
        Item("abs", Item.KARADA, "腹筋10回"),
        Item("weigh", Item.KARADA, "体重をはかる"),
        Item("eyes", Item.KARADA, "目を休ませる"),
        Item("teeth", Item.MITAME, "歯を丁寧にみがく"),
        Item("smile", Item.MITAME, "笑顔を3回つくる"),
        Item("sunscreen", Item.MITAME, "日焼け止めを塗る"),
        Item("lips", Item.MITAME, "唇をケアする"),
        Item("mirror_check", Item.MITAME, "鏡で全身をチェック"),
        Item("deodorant", Item.MITAME, "汗・においケアをする"),
        Item("accessory", Item.MITAME, "アクセサリーを1つ着ける"),
        Item("iron", Item.MITAME, "服のしわを伸ばす"),
        Item("reading", Item.KOKORO, "本を10分読む"),
        Item("tidy", Item.KOKORO, "5分だけ片づける"),
        Item("message", Item.KOKORO, "誰かにひと言送る"),
        Item("laugh", Item.KOKORO, "声を出して笑う"),
        Item("sing", Item.KOKORO, "歌を1曲歌う"),
        Item("tea", Item.KOKORO, "お茶をゆっくり飲む"),
        Item("declare", Item.KOKORO, "目標を声に出す"),
        Item("self_praise", Item.KOKORO, "自分を1つ褒める"),
    )

    // ---------- カスタム習慣（オリジナルチャレンジ） ----------

    const val CUSTOM_ID_PREFIX = "custom_"
    const val CUSTOM_LABEL_MAX_LENGTH = 24

    data class CustomChallenge(
        val id: String,
        val pillar: String,
        val label: String,
        val points: Int,
    ) {
        fun toItem(): Item = Item(id, pillar, label)
    }

    fun isCustomId(id: String): Boolean = id.startsWith(CUSTOM_ID_PREFIX)

    fun customColorForPillar(pillar: String): Int = when (pillar) {
        Item.KARADA -> 0xFF7043
        Item.MITAME -> 0xEC407A
        else -> 0x26C6DA
    }

    fun sanitizeCustomLabel(raw: String): String =
        raw.replace("\r", "").replace("\n", " ").trim().take(CUSTOM_LABEL_MAX_LENGTH)

    fun serializeCustom(c: CustomChallenge): String {
        val safeLabel = sanitizeCustomLabel(c.label)
        val safePoints = c.points.coerceIn(1, 5)
        val safePillar = if (c.pillar in setOf(Item.KARADA, Item.MITAME, Item.KOKORO)) c.pillar else Item.KARADA
        return "${c.id}|$safePillar|$safePoints|$safeLabel"
    }

    fun parseCustom(raw: String): CustomChallenge? {
        val parts = raw.split("|", limit = 4)
        if (parts.size != 4) return null
        val id = parts[0].trim()
        val pillar = parts[1].trim()
        val points = parts[2].toIntOrNull()?.coerceIn(1, 5) ?: return null
        val label = sanitizeCustomLabel(parts[3])
        if (!isCustomId(id) || id.length <= CUSTOM_ID_PREFIX.length || label.isEmpty()) return null
        if (pillar !in setOf(Item.KARADA, Item.MITAME, Item.KOKORO)) return null
        return CustomChallenge(id, pillar, label, points)
    }

    fun itemById(id: String, customs: List<CustomChallenge> = emptyList()): Item? =
        CATALOG.firstOrNull { it.id == id } ?: customs.firstOrNull { it.id == id }?.toItem()

    /** Items the user can currently be served: base pool + unlocked reserves. */
    fun activeItems(unlocked: Set<String>): List<Item> =
        POOL + RESERVE.filter { it.id in unlocked }

    // ---------- v0.7.0: チャレンジ＆ポイント (user's new system) ----------
    // The user picks their own challenges from the whole catalog, does
    // them daily, and earns each challenge's points. A missed challenge
    // costs a flat −1 regardless of its points (user's rule, 2026-11-25).
    // Keeping every set challenge going unlocks more slots.

    /**
     * v0.14.2: the starter challenge (user's request, 2026-11-30). It is
     * in every new user's initial set and completes the moment the app
     * is opened, so the checklist shows one done item right away.
     */
    const val OPEN_GOAL_ID = "open_goal"

    val STARTER: List<Item> = listOf(
        Item(OPEN_GOAL_ID, Item.KOKORO, "アプリを開いて目標を確認する"),
    )

    /** The full selectable catalog: starter + base pool + former reserves + v0.9.0 extras. */
    val CATALOG: List<Item> = STARTER + POOL + RESERVE + EXTRA

    /**
     * Points per challenge, by how hard it is to sustain daily
     * (user's rule: harder to keep up = more points). 1..5.
     */
    val POINTS: Map<String, Int> = mapOf(
        "open_goal" to 1,
        "kintore" to 5, "walk" to 4, "protein" to 2, "bath" to 2, "sleep_prep" to 3,
        "stretch" to 2, "stairs" to 2, "neckroll" to 1,
        "nails" to 2, "skin" to 1, "hair" to 1, "posture" to 3, "clothes" to 2,
        "brow" to 2, "shoes" to 3, "scent" to 1,
        "meditation" to 3, "journal" to 2, "phone_off" to 4, "decide" to 4, "music" to 1,
        "breath" to 1, "sky" to 1, "thanks" to 2,
        // v0.9.0 extras.
        "squat" to 2, "pushup" to 3, "plank" to 3, "radio" to 2, "water" to 1,
        "abs" to 2, "weigh" to 1, "eyes" to 1,
        "teeth" to 1, "smile" to 2, "sunscreen" to 2, "lips" to 1, "mirror_check" to 2,
        "deodorant" to 2, "accessory" to 1, "iron" to 2,
        "reading" to 2, "tidy" to 2, "message" to 2, "laugh" to 1, "sing" to 2,
        "tea" to 1, "declare" to 3, "self_praise" to 2,
    )

    fun pointsOf(id: String, customs: List<CustomChallenge> = emptyList()): Int =
        POINTS[id] ?: customs.firstOrNull { it.id == id }?.points?.coerceIn(1, 5) ?: 1

    /**
     * v0.7.1: each challenge gets its own colour (0xRRGGBB) and a short
     * cheer / benefit line, so picking from the catalog feels fun instead
     * of administrative. Colours are per challenge, not per pillar — the
     * catalog is meant to be colourful.
     */
    val COLORS: Map<String, Int> = mapOf(
        "open_goal" to 0xD4AF37,
        "kintore" to 0xEF5350, "walk" to 0x66BB6A, "protein" to 0xFFCA28, "bath" to 0x42A5F5,
        "sleep_prep" to 0x7E57C2, "stretch" to 0x26A69A, "stairs" to 0xFF7043, "neckroll" to 0x5C6BC0,
        "nails" to 0xEC407A, "skin" to 0x4FC3F7, "hair" to 0xAB47BC, "posture" to 0x9CCC65,
        "clothes" to 0xFFA726, "brow" to 0xBCAAA4, "shoes" to 0xFF8A65, "scent" to 0xBA68C8,
        "meditation" to 0x26C6DA, "journal" to 0xFFEE58, "phone_off" to 0x7C4DFF, "decide" to 0xFF5252,
        "music" to 0xEA80FC, "breath" to 0x80DEEA, "sky" to 0x29B6F6, "thanks" to 0xF06292,
        // v0.9.0 extras — all distinct from the first 24 and each other.
        "squat" to 0x8D6E63, "pushup" to 0x78909C, "plank" to 0xD4E157, "radio" to 0xFFD740,
        "water" to 0x40C4FF, "abs" to 0xFFAB40, "weigh" to 0xB2FF59, "eyes" to 0xA7FFEB,
        "teeth" to 0xECEFF1, "smile" to 0xFFCC80, "sunscreen" to 0xFFE082, "lips" to 0xF48FB1,
        "mirror_check" to 0x90CAF9, "deodorant" to 0xA5D6A7, "accessory" to 0xCE93D8, "iron" to 0xB39DDB,
        "reading" to 0xFFECB3, "tidy" to 0xC5E1A5, "message" to 0x81D4FA, "laugh" to 0xFFF59D,
        "sing" to 0xE1BEE7, "tea" to 0xA1887F, "declare" to 0xEF9A9A, "self_praise" to 0xF8BBD0,
    )

    fun colorOf(id: String, customs: List<CustomChallenge> = emptyList()): Int =
        COLORS[id] ?: customs.firstOrNull { it.id == id }?.let { customColorForPillar(it.pillar) } ?: 0xD4AF37

    /** One cheer / benefit line per challenge, shown on its catalog card. */
    val TAGLINES: Map<String, String> = mapOf(
        "open_goal" to "開いた瞬間に、1つ完了",
        "kintore" to "体が変わると、鏡が楽しくなる",
        "walk" to "歩いた日は、夜ぐっすり",
        "protein" to "筋肉の材料を、毎日少し",
        "bath" to "一日の疲れを、湯で流す",
        "sleep_prep" to "いい明日は、夜の支度から",
        "stretch" to "ほぐれた体は、動きが軽い",
        "stairs" to "日常がそのまま運動になる",
        "neckroll" to "こりが取れると、顔もすっきり",
        "nails" to "手元が整うと、所作が綺麗に",
        "skin" to "触りたくなる肌は、毎日の1分",
        "hair" to "髪が決まると、一日が決まる",
        "posture" to "背筋ひとつで、見え方が変わる",
        "clothes" to "朝の迷いが、ゼロになる",
        "brow" to "眉で顔の印象は、大きく変わる",
        "shoes" to "足元が綺麗な人は、信頼される",
        "scent" to "近づいた時に、ふわっと好印象",
        "meditation" to "頭のざわつきが、静かになる",
        "journal" to "書くと、気持ちが整う",
        "phone_off" to "自分の時間が、取り戻せる",
        "decide" to "「できた」が、自信に変わる",
        "music" to "1曲で、気分は切り替わる",
        "breath" to "3回で、心が落ち着く",
        "sky" to "見上げるだけで、視界が広がる",
        "thanks" to "伝えた分だけ、関係が温まる",
        // v0.9.0 extras.
        "squat" to "小さな負荷が、脚を作る",
        "pushup" to "胸と腕に、効く実感",
        "plank" to "体幹が、姿勢を支える",
        "radio" to "全身が、目覚める",
        "water" to "うるおいは、内側から",
        "abs" to "お腹まわりが、引き締まる",
        "weigh" to "数字が見えると、整えやすい",
        "eyes" to "遠くを見て、目をリセット",
        "teeth" to "口元が清潔だと、笑顔に自信",
        "smile" to "笑顔は、練習で育つ",
        "sunscreen" to "未来の肌を、今日守る",
        "lips" to "唇がうるおうと、顔が明るい",
        "mirror_check" to "出かける前の、30秒",
        "deodorant" to "近くても、安心な自分に",
        "accessory" to "1つの小物で、印象が締まる",
        "iron" to "しわのない服は、それだけで清潔感",
        "reading" to "10分で、頭に新しい景色",
        "tidy" to "空間が整うと、心も整う",
        "message" to "ひと言が、つながりを温める",
        "laugh" to "笑った分だけ、軽くなる",
        "sing" to "歌うと、呼吸も気分も深くなる",
        "tea" to "温かい一杯が、ひと息になる",
        "declare" to "口に出すと、体が動き出す",
        "self_praise" to "褒めた分だけ、自分が味方になる",
    )

    fun taglineOf(id: String, customs: List<CustomChallenge> = emptyList()): String =
        TAGLINES[id] ?: if (customs.any { it.id == id } || isCustomId(id)) "自分だけのオリジナル習慣" else ""

    /**
     * v0.10.0: genres — cross-cutting shelves over the catalog so the
     * user can browse by angle (quick wins, movement, what health data
     * could auto-check, mental care, grooming, morning, night) instead
     * of only by pillar (user's request, 2026-11-27). A challenge may
     * sit on several shelves; together they cover the whole catalog.
     */
    data class Genre(val id: String, val title: String, val caption: String, val itemIds: List<String>)

    val GENRES: List<Genre> = listOf(
        Genre(
            "quick", "すぐできる系", "1ポイントの軽いものだけ。1分で終わる日にも",
            listOf(
                "open_goal", "neckroll", "skin", "hair", "scent", "music", "breath", "sky",
                "water", "weigh", "eyes", "teeth", "lips", "accessory", "laugh", "tea",
            ),
        ),
        Genre(
            "morning", "朝にいい系", "朝のひと手間で、一日の滑り出しをよくする",
            listOf("sky", "water", "radio", "teeth", "mirror_check", "protein", "stretch", "breath"),
        ),
        Genre(
            "move", "うごかす系", "体を動かすもの。運動不足の解消に",
            listOf(
                "kintore", "walk", "stretch", "stairs", "posture", "neckroll",
                "squat", "pushup", "plank", "radio", "abs",
            ),
        ),
        Genre(
            "health", "ヘルスケアで自動チェックできる系",
            "歩数・階数・体重・筋トレ・睡眠・瞑想の6項目。プロフィールから連携すると自動チェック",
            listOf("walk", "stairs", "weigh", "sleep_prep", "meditation", "kintore"),
        ),
        Genre(
            "groom", "みためを整える系", "身だしなみと清潔感を上げるもの",
            listOf(
                "nails", "skin", "hair", "posture", "clothes", "brow", "shoes", "scent",
                "teeth", "smile", "sunscreen", "lips", "mirror_check", "deodorant", "accessory", "iron",
            ),
        ),
        Genre(
            "mental", "メンタル系", "気持ちを整えるもの。「ありがとうを伝える」もここ",
            listOf(
                "open_goal", "meditation", "journal", "phone_off", "decide", "music", "breath", "sky",
                "thanks", "reading", "tidy", "message", "laugh", "sing", "tea",
                "self_praise", "declare", "bath", "smile",
            ),
        ),
        Genre(
            "night", "夜の仕上げ系", "寝る前のひと手間で、明日を軽くする",
            listOf("sleep_prep", "bath", "phone_off", "clothes", "journal", "stretch", "skin", "lips", "tea"),
        ),
    )

    fun genreById(id: String): Genre? = GENRES.firstOrNull { it.id == id }

    // ---------- v0.11.0: Health Connect auto-check ----------

    /** One day of health data, as read from Health Connect. */
    data class HealthFacts(
        val steps: Int = 0,
        val floors: Double = 0.0,
        val hasWeight: Boolean = false,
        val hasExercise: Boolean = false,
        val hasMindfulness: Boolean = false,
        /** Fell asleep on that date (before midnight), per the sleep record. */
        val sleptBeforeMidnight: Boolean = false,
    )

    /** The walk challenge's own yardstick (its label says 目安 8,000歩）. */
    const val AUTO_STEP_GOAL = 8000

    /**
     * Which challenges the day's health data proves done. Deliberately
     * conservative: the Health Connect reader filters by type and duration
     * before preparing these facts. Specific bodyweight exercises remain manual.
     */
    fun autoDoneIds(facts: HealthFacts): Set<String> {
        val out = mutableSetOf<String>()
        if (facts.steps >= AUTO_STEP_GOAL) out += "walk"
        if (facts.floors >= 1.0) out += "stairs"
        if (facts.hasWeight) out += "weigh"
        if (facts.hasExercise) out += "kintore"
        if (facts.hasMindfulness) out += "meditation"
        if (facts.sleptBeforeMidnight) out += "sleep_prep"
        return out
    }

    /** Points actually earned on a day: completed challenges pay their points. */
    // ---- v0.12.0: accumulation series for the pride graph ----

    private fun doneDate(entry: String): LocalDate? =
        runCatching { LocalDate.parse(entry.substringAfterLast('@')) }.getOrNull()

    // ---- v0.15.1: 「自動で付く完了」と「本人の行為による完了」を分ける ----
    //
    // open_goal は開いた瞬間に自動で完了する（ユーザー指示・1pt・チェック
    // リストが1件埋まる体験は残す）。ただし本人の行為ではないので、
    // 「続けた」「積み重ねた」「全部できた」を測る判定からは外す：
    // 連続日数・累計・グラフ・枠解放の all-done・バディの台詞・復帰判定。
    // ポイント残高（score_total）と今日の獲得は従来どおり 1pt を数える。
    // 保存データ（"open_goal@日付"）は一切書き換えず、読む側で除く
    // ので、過去の記録も同じ規則で決定的・冪等に再解釈される。

    /** True for completions the app grants by itself (not the user's act). */
    fun isAutoCompletion(entry: String): Boolean =
        entry.substringBeforeLast('@') == OPEN_GOAL_ID

    /** [done] without the auto-granted completions. */
    fun ownDone(done: Set<String>): Set<String> = done.filterNot { isAutoCompletion(it) }.toSet()

    /** Challenge ids the user must act on themselves (starter excluded). */
    fun ownIds(ids: Collection<String>): List<String> = ids.filter { it != OPEN_GOAL_ID }

    /** 累計「できた」回数 — the user's own completions only. */
    fun achievementCount(done: Set<String>): Int = ownDone(done).count { doneDate(it) != null }

    /**
     * Did the user finish their whole set (settlement all-done)? The
     * starter is ignored on both sides, and a set with nothing but the
     * starter can never be all-done — opening the app alone is not it.
     */
    fun isAllDone(setIds: List<String>, doneIds: Set<String>): Boolean {
        val own = ownIds(setIds)
        return own.isNotEmpty() && doneIds.containsAll(own)
    }

    /** Most recent day before [today] with a completion of the user's own. */
    fun lastActiveDay(done: Set<String>, today: LocalDate): LocalDate? =
        ownDone(done).mapNotNull { doneDate(it) }.filter { it.isBefore(today) }.maxOrNull()

    /** Completions per day over the window ending at [end], oldest first. */
    fun dailyCounts(done: Set<String>, end: LocalDate, days: Int): List<Int> {
        val byDay = HashMap<LocalDate, Int>()
        for (e in ownDone(done)) {
            val d = doneDate(e) ?: continue
            byDay[d] = (byDay[d] ?: 0) + 1
        }
        return (days - 1 downTo 0).map { off -> byDay[end.minusDays(off.toLong())] ?: 0 }
    }

    /** Cumulative completions up to each day of the window (all earlier
     *  history is folded into the first day, so the mountain never resets). */
    fun cumulativeSeries(done: Set<String>, end: LocalDate, days: Int): List<Int> {
        val start = end.minusDays((days - 1).toLong())
        var run = ownDone(done).count { e -> doneDate(e)?.isBefore(start) == true }
        return dailyCounts(done, end, days).map { c -> run += c; run }
    }

    /** Consecutive days with at least one completion, ending today — or
     *  yesterday, so a fresh morning does not read as a broken streak. */
    fun currentStreak(done: Set<String>, today: LocalDate): Int {
        val days = ownDone(done).mapNotNull { doneDate(it) }.toSet()
        var cursor = if (today in days) today else today.minusDays(1)
        var streak = 0
        while (cursor in days) {
            streak++
            cursor = cursor.minusDays(1)
        }
        return streak
    }

    /** 過去の記録を通じた自己ベスト連続日数（本人の完了のみ）。 */
    fun longestStreak(done: Set<String>): Int {
        val sorted = ownDone(done).mapNotNull { doneDate(it) }.toSortedSet()
        if (sorted.isEmpty()) return 0
        var best = 1
        var current = 1
        var prev: LocalDate? = null
        for (d in sorted) {
            if (prev != null) {
                current = if (prev.plusDays(1) == d) current + 1 else 1
                if (current > best) best = current
            }
            prev = d
        }
        return best
    }

    data class PillarStat(val pillar: String, val count: Int, val ratio: Float)

    /** 3柱（からだ・みため・こころ）ごとの累計完了回数と比率。 */
    fun pillarBreakdown(
        done: Set<String>,
        customs: List<CustomChallenge> = emptyList(),
    ): List<PillarStat> {
        val counts = mutableMapOf(
            Item.KARADA to 0,
            Item.MITAME to 0,
            Item.KOKORO to 0,
        )
        for (entry in ownDone(done)) {
            if (doneDate(entry) == null) continue
            val id = entry.substringBeforeLast('@')
            val item = itemById(id, customs) ?: continue
            if (item.pillar in counts) {
                counts[item.pillar] = (counts[item.pillar] ?: 0) + 1
            }
        }
        val total = counts.values.sum()
        return listOf(Item.KARADA, Item.MITAME, Item.KOKORO).map { p ->
            val c = counts[p] ?: 0
            PillarStat(p, c, if (total > 0) c.toFloat() / total.toFloat() else 0f)
        }
    }

    /** 3柱バランスに応じたひと言コメント。 */
    fun pillarBalanceHint(stats: List<PillarStat>): String {
        val total = stats.sumOf { it.count }
        if (total == 0) return "完了が増えると、3つの柱のバランスが見えてくる。"
        val empty = stats.firstOrNull { it.count == 0 }
        if (empty != null && total >= 3) {
            return "「${empty.pillar}」も1つ足すと、全体の印象がさらに整うよ。"
        }
        val min = stats.minByOrNull { it.count }
        val max = stats.maxByOrNull { it.count }
        if (min != null && max != null && max.count - min.count <= 2 && min.count > 0) {
            return "3つの柱がバランスよく積み上がってる。"
        }
        return "いまは「${max?.pillar ?: Item.KARADA}」が中心。自分のペースで広げていこう。"
    }

    const val DEFAULT_USER_GOAL = "自分のこと、昨日より少し好きになる。"
    const val USER_GOAL_MAX_LENGTH = 40

    fun sanitizeUserGoal(raw: String): String =
        raw.replace("\r", "").replace("\n", " ").trim().take(USER_GOAL_MAX_LENGTH)

    /** Points earned from completions alone (settlement misses are not
     *  subtracted — this is the pride number, not the balance). */
    fun earnedPoints(done: Set<String>, customs: List<CustomChallenge> = emptyList()): Int =
        ownDone(done).sumOf { e ->
            val id = e.substringBeforeLast('@')
            if (doneDate(e) != null && itemById(id, customs) != null) pointsOf(id, customs) else 0
        }

    fun dayEarned(
        setIds: List<String>,
        doneIds: Set<String>,
        bonusId: String? = null,
        customs: List<CustomChallenge> = emptyList(),
    ): Int {
        val earned = setIds.toSet().intersect(doneIds).sumOf { pointsOf(it, customs) }
        return if (bonusId != null && bonusId !in setIds && bonusId in doneIds) earned + pointsOf(bonusId, customs) else earned
    }

    // ---- v0.13.0: 今日の空 — the day's reason comes from outside ----
    //
    // Shared design premise (user, 2026-11-27): the app does not invent
    // reasons; it rides on reasons already turning in the world (here:
    // the weather). Facts are delivered quietly, never hyped. A missed
    // bonus is never punished — the sky pick lives outside the settled
    // set, so settlement can only ever add its points, never subtract.

    enum class SkyKind { RAIN, HOT, COLD, UV, WINDY, CLEAR, MILD }

    /** One day's forecast facts (Open-Meteo daily values). */
    data class DaySky(
        val code: Int,
        val tempMax: Double,
        val tempMin: Double,
        val uvMax: Double,
        val precipProb: Int,
        val windMaxKmh: Double,
    )

    /** WMO codes that keep the day indoors (drizzle/rain/snow/storm). */
    private val INDOOR_CODES = setOf(
        51, 53, 55, 56, 57, 61, 63, 65, 66, 67,
        71, 73, 75, 77, 80, 81, 82, 85, 86, 95, 96, 99,
    )

    fun skyKind(sky: DaySky): SkyKind = when {
        sky.code in INDOOR_CODES || sky.precipProb >= 50 -> SkyKind.RAIN
        sky.tempMax >= 30.0 -> SkyKind.HOT
        sky.tempMin <= 5.0 -> SkyKind.COLD
        sky.uvMax >= 6.0 -> SkyKind.UV
        sky.windMaxKmh >= 36.0 -> SkyKind.WINDY
        sky.code == 0 || sky.code == 1 -> SkyKind.CLEAR
        else -> SkyKind.MILD
    }

    /** Short weather label for the card's fact line. */
    fun skyCodeLabel(code: Int): String = when (code) {
        0 -> "晴れ"
        1, 2 -> "晴れ時々くもり"
        3 -> "くもり"
        45, 48 -> "霧"
        51, 53, 55, 56, 57 -> "霧雨"
        61, 63, 65, 66, 67, 80, 81, 82 -> "雨"
        71, 73, 75, 77, 85, 86 -> "雪"
        95, 96, 99 -> "雷雨"
        else -> "くもり"
    }

    /** The fact line: label + the day's high, nothing dressed up. */
    fun skyFactLine(sky: DaySky): String =
        "${skyCodeLabel(sky.code)}・${Math.round(sky.tempMax)}℃"

    /** The buddy's quiet word for the day. [welcomeBack] is for a return
     *  after a gap — coming back is the event worth naming. */
    fun skyMessage(kind: SkyKind, welcomeBack: Boolean): String {
        val base = when (kind) {
            SkyKind.RAIN -> "室内でできるやつを置いといたよ。"
            SkyKind.HOT -> "暑くなりそう。軽めのやつを置いといたよ。"
            SkyKind.COLD -> "冷えそうな日。温まるやつを置いといたよ。"
            SkyKind.UV -> "日差しが強そう。ケアのやつを置いといたよ。"
            SkyKind.WINDY -> "風の強い日。室内のやつを置いといたよ。"
            SkyKind.CLEAR -> "外のやつが合う日。1つ置いといたよ。"
            SkyKind.MILD -> "穏やかな日。今日の分に1つ置いといたよ。"
        }
        return if (welcomeBack) "おかえり。$base" else base
    }

    private val SKY_POOLS: Map<SkyKind, List<String>> = mapOf(
        SkyKind.RAIN to listOf("plank", "stretch", "squat", "tidy", "reading", "pushup"),
        SkyKind.HOT to listOf("water", "skin", "breath", "eyes", "sunscreen"),
        SkyKind.COLD to listOf("bath", "stretch", "radio", "tea", "neckroll"),
        SkyKind.UV to listOf("sunscreen", "skin", "lips", "deodorant"),
        SkyKind.WINDY to listOf("meditation", "journal", "tidy", "breath"),
        SkyKind.CLEAR to listOf("walk", "stairs", "posture", "sky"),
        SkyKind.MILD to listOf("walk", "stretch", "music", "smile", "weigh"),
    )

    /**
     * The day's sky pick: a pool entry not already in the user's set,
     * rotated by day-of-year so consecutive days do not repeat the same
     * pick. Null when the whole pool is already in the set.
     */
    fun skyPick(kind: SkyKind, date: LocalDate, exclude: Set<String>): String? {
        val pool = SKY_POOLS[kind].orEmpty().filter { it !in exclude && itemById(it) != null }
        if (pool.isEmpty()) return null
        return pool[date.dayOfYear % pool.size]
    }

    // ---- 頻度設定（毎日 / 週N回 / 曜日指定）と枠外スターター ----

    sealed class ChallengeSchedule {
        object Daily : ChallengeSchedule()
        data class Weekly(val timesPerWeek: Int) : ChallengeSchedule()
        data class Weekdays(val days: Set<DayOfWeek>) : ChallengeSchedule()
    }

    /** デフォルト頻度：筋トレは週3回、爪・眉・靴・服のしわは週1回、その他は毎日。 */
    val DEFAULT_SCHEDULES: Map<String, ChallengeSchedule> = mapOf(
        "kintore" to ChallengeSchedule.Weekly(3),
        "nails" to ChallengeSchedule.Weekly(1),
        "brow" to ChallengeSchedule.Weekly(1),
        "shoes" to ChallengeSchedule.Weekly(1),
        "iron" to ChallengeSchedule.Weekly(1),
    )

    val SCHEDULE_PRESETS: List<Pair<String, ChallengeSchedule>> = listOf(
        "毎日" to ChallengeSchedule.Daily,
        "週1回" to ChallengeSchedule.Weekly(1),
        "週2回" to ChallengeSchedule.Weekly(2),
        "週3回" to ChallengeSchedule.Weekly(3),
        "月・水・金" to ChallengeSchedule.Weekdays(setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)),
        "火・木・土" to ChallengeSchedule.Weekdays(setOf(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY)),
        "土・日" to ChallengeSchedule.Weekdays(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)),
    )

    fun scheduleOf(
        id: String,
        overrides: Map<String, ChallengeSchedule> = emptyMap(),
    ): ChallengeSchedule {
        if (id == OPEN_GOAL_ID) return ChallengeSchedule.Daily
        return overrides[id] ?: DEFAULT_SCHEDULES[id] ?: ChallengeSchedule.Daily
    }

    fun scheduleLabel(schedule: ChallengeSchedule): String = when (schedule) {
        ChallengeSchedule.Daily -> "毎日"
        is ChallengeSchedule.Weekly -> "週${schedule.timesPerWeek}回"
        is ChallengeSchedule.Weekdays ->
            schedule.days.sortedBy { it.value }
                .joinToString("・") { "月火水木金土日"[it.value - 1].toString() }
    }

    fun serializeSchedule(schedule: ChallengeSchedule): String = when (schedule) {
        ChallengeSchedule.Daily -> "daily"
        is ChallengeSchedule.Weekly -> "weekly:${schedule.timesPerWeek.coerceIn(1, 6)}"
        is ChallengeSchedule.Weekdays ->
            "weekdays:${schedule.days.sortedBy { it.value }.joinToString(",") { it.value.toString() }}"
    }

    fun parseSchedule(raw: String?): ChallengeSchedule? {
        if (raw.isNullOrBlank()) return null
        if (raw == "daily") return ChallengeSchedule.Daily
        if (raw.startsWith("weekly:")) {
            val n = raw.substringAfter("weekly:").toIntOrNull() ?: return null
            return ChallengeSchedule.Weekly(n.coerceIn(1, 6))
        }
        if (raw.startsWith("weekdays:")) {
            val days = raw.substringAfter("weekdays:").split(",")
                .mapNotNull { it.toIntOrNull()?.takeIf { v -> v in 1..7 }?.let(DayOfWeek::of) }
                .toSet()
            if (days.isNotEmpty()) return ChallengeSchedule.Weekdays(days)
        }
        return null
    }

    /** open_goal は枠外（スターター）。枠を消費するのは本人のチャレンジのみ。 */
    fun usedSlots(setIds: Collection<String>): Int = ownIds(setIds).size

    fun canAddToSet(id: String, setIds: Collection<String>, slots: Int): Boolean =
        id !in setIds && (id == OPEN_GOAL_ID || usedSlots(setIds) < slots)

    /** [date] が属する週（月〜日）のうち [date] までの完了回数。 */
    fun weekCompletions(id: String, done: Set<String>, date: LocalDate): Int {
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        var count = 0
        var d = monday
        while (!d.isAfter(date)) {
            if ("$id@$d" in done) count++
            d = d.plusDays(1)
        }
        return count
    }

    /** [date] が属する週（月〜日）のうち [date] より前の完了回数。 */
    fun weekCompletionsBefore(id: String, done: Set<String>, date: LocalDate): Int {
        val monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        var count = 0
        var d = monday
        while (d.isBefore(date)) {
            if ("$id@$d" in done) count++
            d = d.plusDays(1)
        }
        return count
    }

    /** その日に必ず完了すべき対象か（毎日、または曜日指定の該当曜日）。 */
    fun isDueOn(
        id: String,
        date: LocalDate,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
    ): Boolean {
        if (id == OPEN_GOAL_ID) return false
        return when (val s = scheduleOf(id, schedules)) {
            ChallengeSchedule.Daily -> true
            is ChallengeSchedule.Weekdays -> date.dayOfWeek in s.days
            is ChallengeSchedule.Weekly -> false
        }
    }

    /** 休養日（曜日指定の非対象日、または週N回で前日までに今週目標を達成済み）。 */
    fun isRestDay(
        id: String,
        date: LocalDate,
        done: Set<String>,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
    ): Boolean {
        if (id == OPEN_GOAL_ID) return false
        return when (val s = scheduleOf(id, schedules)) {
            ChallengeSchedule.Daily -> false
            is ChallengeSchedule.Weekdays -> date.dayOfWeek !in s.days
            is ChallengeSchedule.Weekly -> weekCompletionsBefore(id, done, date) >= s.timesPerWeek
        }
    }

    /**
     * 頻度を考慮した未完了ペナルティ件数。
     * - open_goal（枠外スターター）は減点なし
     * - 毎日：未完了なら1
     * - 曜日指定：対象曜日のみ未完了で1（休養日は0）
     * - 週N回：日曜精算時に週内完了数がN未満なら1（月〜土は0）
     */
    fun dayMisses(
        setIds: List<String>,
        doneIds: Set<String>,
        date: LocalDate,
        allDone: Set<String>,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
    ): Int = ownIds(setIds).count { id ->
        when (val s = scheduleOf(id, schedules)) {
            ChallengeSchedule.Daily -> id !in doneIds
            is ChallengeSchedule.Weekdays -> date.dayOfWeek in s.days && id !in doneIds
            is ChallengeSchedule.Weekly ->
                date.dayOfWeek == DayOfWeek.SUNDAY && weekCompletions(id, allDone, date) < s.timesPerWeek
        }
    }

    /**
     * The day's settlement delta (legacy daily-only overload kept for compatibility).
     */
    fun dayDelta(setIds: List<String>, doneIds: Set<String>, bonusId: String? = null): Int =
        dayEarned(setIds, doneIds, bonusId) - setIds.count { it !in doneIds }

    /** Schedule-aware settlement delta: done = +points, schedule miss = −1 each. */
    fun dayDelta(
        setIds: List<String>,
        doneIds: Set<String>,
        date: LocalDate,
        allDone: Set<String>,
        bonusId: String? = null,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
        customs: List<CustomChallenge> = emptyList(),
    ): Int = dayEarned(setIds, doneIds, bonusId, customs) - dayMisses(setIds, doneIds, date, allDone, schedules)

    // ---- リマインダー通知 ----

    const val DEFAULT_REMINDER_HOUR = 21
    const val DEFAULT_REMINDER_MINUTE = 0

    /** 次回リマインダー時刻（エポックミリ秒）。当日分が未来なら当日、過ぎていれば翌日。 */
    fun nextReminderTriggerMillis(now: ZonedDateTime, hour: Int, minute: Int): Long {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val candidate = now.withHour(h).withMinute(m).withSecond(0).withNano(0)
        val target = if (candidate.isAfter(now)) candidate else candidate.plusDays(1)
        return target.toInstant().toEpochMilli()
    }

    /** リマインダー対象となる「今日の未完了かつ休養日でない自分のチャレンジ」件数。 */
    fun pendingReminderCount(
        setIds: List<String>,
        doneIds: Set<String>,
        date: LocalDate,
        allDone: Set<String>,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
    ): Int = ownIds(setIds).count { id ->
        id !in doneIds && !isRestDay(id, date, allDone, schedules)
    }

    /** 未完了がある日だけ通知本文を返す。すべて終わっている日は null（通知しない）。 */
    fun reminderMessage(pendingCount: Int): String? = when {
        pendingCount <= 0 -> null
        pendingCount == 1 -> "今日のチャレンジ、あと1件。仕上げていこう。"
        else -> "今日のチャレンジ、あと${pendingCount}件。できる分だけでも整えていこう。"
    }

    const val INITIAL_SLOTS = 3
    const val MAX_SLOTS = 6

    /**
     * The onboarding practice item. Never the auto-checked opener:
     * tapping "アプリを開いた" does not teach the gesture.
     */
    fun trialItem(focus: String?): Item {
        val pillar = focus ?: Item.KARADA
        return CATALOG
            .filter { it.pillar == pillar && it.id != OPEN_GOAL_ID }
            .minBy { pointsOf(it.id) }
    }

    /**
     * The first 今日 for a brand-new user: the opener, the trial they
     * actually tapped, then easy 1-point tasks, up to [INITIAL_SLOTS].
     * Existing saves are never passed through here.
     */
    fun initialChallengeSet(focus: String?, trialId: String?): List<String> {
        val gentle = when (focus) {
            Item.KARADA -> listOf("water", "neckroll")
            Item.MITAME -> listOf("skin", "hair")
            Item.KOKORO -> listOf("music", "breath")
            else -> listOf("water", "music")
        }
        val ids = mutableListOf(OPEN_GOAL_ID)
        if (!trialId.isNullOrEmpty() && trialId != OPEN_GOAL_ID && itemById(trialId) != null) {
            ids += trialId
        }
        for (id in gentle) {
            if (ids.size >= INITIAL_SLOTS) break
            if (id !in ids && itemById(id) != null) ids += id
        }
        return ids
    }

    /** Consecutive all-done days needed to unlock one more slot. */
    const val UNLOCK_STREAK_DAYS = 3

    /** Slot-unlock state, advanced once per settled day. */
    data class UnlockState(val slots: Int, val streak: Int, val pendingUnlock: Boolean)

    enum class DayOutcome { ALL_DONE, REST, MISSED }

    /**
     * 精算日の評価：
     * - 自分のチャレンジが空、または頻度上の未達あり → MISSED（連続リセット）
     * - 対象項目あり（かつ全完了）または休養日に自主完了あり → ALL_DONE（連続+1）
     * - 休養日で未達なし・完了なし → REST（連続を維持、リセットしない）
     */
    fun evaluateSettledDay(
        setIds: List<String>,
        doneIds: Set<String>,
        date: LocalDate,
        allDone: Set<String>,
        schedules: Map<String, ChallengeSchedule> = emptyMap(),
    ): DayOutcome {
        val own = ownIds(setIds)
        if (own.isEmpty()) return DayOutcome.MISSED
        if (dayMisses(own, doneIds, date, allDone, schedules) > 0) return DayOutcome.MISSED
        val hasDue = own.any { isDueOn(it, date, schedules) }
        val didAnyOwn = own.any { it in doneIds }
        return if (hasDue || didAnyOwn) DayOutcome.ALL_DONE else DayOutcome.REST
    }

    /**
     * Advance the unlock state by one settled day. An all-done day grows
     * the streak; any miss resets it. Reaching the streak target with a
     * free slot available unlocks +1 slot and flags the celebration.
     */
    fun applySettledDay(state: UnlockState, allDone: Boolean): UnlockState {
        if (!allDone) return state.copy(streak = 0)
        val streak = state.streak + 1
        return when {
            streak >= UNLOCK_STREAK_DAYS && state.slots < MAX_SLOTS ->
                UnlockState(state.slots + 1, 0, pendingUnlock = true)
            streak >= UNLOCK_STREAK_DAYS -> state.copy(streak = 0)
            else -> state.copy(streak = streak)
        }
    }

    fun applySettledDay(state: UnlockState, outcome: DayOutcome): UnlockState = when (outcome) {
        DayOutcome.ALL_DONE -> applySettledDay(state, true)
        DayOutcome.REST -> state
        DayOutcome.MISSED -> applySettledDay(state, false)
    }

    /** Next locked reserve of a pillar (the graduation reward), if any. */
    fun nextReserve(pillar: String, unlocked: Set<String>): Item? =
        RESERVE.firstOrNull { it.pillar == pillar && it.id !in unlocked }

    /**
     * Pick today's 3 items: one per pillar.
     * Rules: training days (Mon/Wed/Fri) prefer 筋トレ for からだ; otherwise
     * the least-recently-picked item of the pillar goes first (v0.6.0, UX
     * review U3 — the even cycling that used to be focus-only is now the
     * rule for every pillar, so nothing starves: over 180 days every item
     * of a pillar is served within a few counts of its neighbours).
     * Yesterday's unfinished items are NOT carried over on purpose —
     * selection never reads "what you failed".
     * Items resting after a graduation are excluded while they rest, and
     * this function never throws (U1): if a pillar's candidates were
     * somehow all resting, it falls back to the pillar itself instead of
     * crashing the today screen.
     * The onboarding focus answer is kept in prefs but no longer changes
     * selection — even cycling now covers every pillar.
     */
    fun pickToday(
        date: LocalDate,
        recentPicks: Map<String, LocalDate>, // itemId -> last picked date
        resting: Set<String>, // itemIds currently out of the pool (graduation rest)
        focusPillar: String? = null, // kept for call compatibility; see note above
        unlocked: Set<String> = emptySet(),
    ): List<Item> {
        val active = activeItems(unlocked)
        val pillars = listOf(Item.KARADA, Item.MITAME, Item.KOKORO)
        return pillars.map { pillar ->
            val inPillar = active.filter { it.pillar == pillar }
            val candidates = inPillar.filter { it.id !in resting }
            val usable = if (candidates.isNotEmpty()) candidates else inPillar
            if (pillar == Item.KARADA &&
                date.dayOfWeek in listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
            ) {
                usable.firstOrNull { it.id == "kintore" }?.let { return@map it }
            }
            // Least-recently-picked first; never-picked counts as oldest,
            // ties break by pool order so the choice is deterministic.
            usable.minWithOrNull(
                compareBy({ recentPicks[it.id] ?: LocalDate.MIN }, { inPillar.indexOf(it) }),
            ) ?: usable.first()
        }
    }

    /** Onboarding window dots: first index of the visible window (skill rule). */
    fun dotWindowStart(total: Int, current: Int, window: Int = 5): Int {
        if (total <= window) return 0
        return (current - window / 2).coerceIn(0, total - window)
    }

    /** Praise rotation: never repeat the previous index. */
    fun pickPraiseIndex(last: Int, size: Int, seed: Int): Int {
        if (size <= 1) return 0
        var i = ((seed % size) + size) % size
        if (i == last) i = (i + 1) % size
        return i
    }

    /** Next candidate for a pillar when the user swaps today's item (once/day). */
    fun swapCandidate(
        pillar: String,
        excludeIds: Set<String>,
        resting: Set<String>,
        seed: Int,
        unlocked: Set<String> = emptySet(),
    ): Item? {
        val candidates = activeItems(unlocked).filter {
            it.pillar == pillar && it.id !in excludeIds && it.id !in resting
        }
        if (candidates.isEmpty()) return null
        return candidates[seed % candidates.size]
    }

    /** Graduation threshold (design v0.4 §4): reachable under the pick rules. */
    const val GRADUATION_THRESHOLD = 5

    /**
     * How long a graduated item rests before it quietly returns to the
     * candidate pool (v0.6.0 re-review fix for U2). Graduation used to be
     * a permanent removal, which no finite reserve pool could offset —
     * the most diligent user's pillars converged to 2 alternating items
     * forever. As a rest, graduation keeps its honour (the badge in the
     * わたし screen is permanent) while the rotation width is structurally
     * preserved: over a simulated 730 days of completing everything and
     * accepting every graduation, every pillar keeps serving at least 6
     * distinct items in any rolling 30-day window.
     */
    const val GRADUATION_REST_DAYS = 60L

    /**
     * U1 guard: a pillar always keeps at least this many active items, so
     * graduation proposals stop before the pool can run dry.
     */
    const val MIN_ACTIVE_PER_PILLAR = 2

    /** Completions inside the trailing 21-day window (today included). */
    fun countInWindow(completionDates: List<LocalDate>, today: LocalDate): Int {
        val from = today.minusDays(20)
        return completionDates.count { !it.isBefore(from) && !it.isAfter(today) }
    }

    /** Graduation (design v0.4 §4): 5 completions within the last 21 days. */
    fun isGraduationReady(completionDates: List<LocalDate>, today: LocalDate): Boolean =
        countInWindow(completionDates, today) >= GRADUATION_THRESHOLD

    /**
     * Items that may be proposed for graduation right now: ready by count,
     * not currently resting, AND their pillar keeps more than
     * [MIN_ACTIVE_PER_PILLAR] active items after the graduation (U1 — the
     * proposal itself can never drain a pillar, no matter how often the
     * user accepts). An item whose rest has ended can be proposed again.
     */
    fun graduationCandidates(
        completions: Map<String, List<LocalDate>>,
        today: LocalDate,
        resting: Set<String>,
        unlocked: Set<String>,
    ): List<Item> {
        val active = activeItems(unlocked).filter { it.id !in resting }
        val perPillar = active.groupingBy { it.pillar }.eachCount()
        return active.filter { item ->
            (perPillar[item.pillar] ?: 0) > MIN_ACTIVE_PER_PILLAR &&
                isGraduationReady(completions[item.id] ?: emptyList(), today)
        }
    }

    // ---------- Buddy lines (v0.6.0, UX review U4) ----------
    // The buddy used to say one fixed line per time band. It now reacts to
    // the day's state, and even the plain greetings rotate by date so the
    // same sentence never sits on the screen day after day. Hot-blooded
    // but never pushy — energy without pressure, and never a word of
    // blame for a gap.

    private val GREETINGS_MORNING = listOf(
        "おはよう！今日も整えていこう！",
        "おはよう。まずは1つからでいい。",
        "おはよう。お店の灯りをつけたよ。",
    )
    private val GREETINGS_MIDDAY = listOf(
        "こんにちは！調子はどうだい？",
        "こんにちは。できるところからでいいよ。",
        "こんにちは！午後も自分のペースで。",
    )
    private val GREETINGS_EVENING = listOf(
        "おつかれさま！今日もよくやってる！",
        "おつかれさま。残りは無理のない分だけでいい。",
        "おつかれさま！今日の分、一緒に見よう。",
    )
    private val GREETINGS_NIGHT = listOf(
        "夜だな。無理せずいこう。おつかれさま！",
        "夜の店番は任せて。ゆっくり休んでね。",
        "遅くまでおつかれさま。今日はここまででも十分。",
    )
    private val LINES_SOME_DONE = listOf(
        "窓の向こうに、海が見えたよ。",
        "その調子。あとは急がなくていい。",
        "できた分だけ、ちゃんと積み上がってる。",
    )
    private val LINES_ALL_DONE = listOf(
        "全部できた！今日はもう十分だ。",
        "全部完了。よく整えたね！",
        "全部完了！看板も金色だよ。",
    )
    private val LINES_RETURN = listOf(
        "おかえり。灯りをつけて待ってたよ。",
        "久しぶり。今日もここからでいい。",
        "戻ってきてくれて嬉しいよ。",
    )
    private val LINES_UNLOCK_NEAR = listOf(
        "あと1日、全部できたら、もう1つ選べるよ。",
        "もう1つまであと少し。その調子でいこう。",
    )

    private fun greetingPoolForHour(hour: Int): List<String> = when (hour) {
        in 5..10 -> GREETINGS_MORNING
        in 11..16 -> GREETINGS_MIDDAY
        in 17..22 -> GREETINGS_EVENING
        else -> GREETINGS_NIGHT
    }

    /** The canonical greeting of a time band (first line of its pool). */
    fun greetingForHour(hour: Int): String = greetingPoolForHour(hour).first()

    /**
     * What the buddy says on the today screen. Priority: finishing the
     * whole set beats everything; progress beats a plain greeting; a user
     * returning after 3+ days without a completion is welcomed back,
     * never blamed; a slot unlock one day away is pointed at. Lines
     * rotate by date so they change daily but stay stable within a day.
     */
    fun buddyLine(
        hour: Int,
        date: LocalDate,
        doneToday: Int,
        totalToday: Int,
        lastActive: LocalDate?,
        unlockNear: Boolean,
    ): String {
        val seed = date.dayOfYear
        return when {
            totalToday > 0 && doneToday >= totalToday -> LINES_ALL_DONE[seed % LINES_ALL_DONE.size]
            doneToday > 0 -> LINES_SOME_DONE[(seed + doneToday) % LINES_SOME_DONE.size]
            lastActive != null && !lastActive.isAfter(date.minusDays(3)) ->
                LINES_RETURN[seed % LINES_RETURN.size]
            unlockNear -> LINES_UNLOCK_NEAR[seed % LINES_UNLOCK_NEAR.size]
            else -> greetingPoolForHour(hour)[seed % greetingPoolForHour(hour).size]
        }
    }
}
