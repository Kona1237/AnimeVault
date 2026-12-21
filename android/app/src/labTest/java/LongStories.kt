package pl.jankonkol.animevault

internal object LongStories {
    private val heroes = listOf(
        "Zegarmistrz Lekarz Fotograf Weterynarz Listonosz Kowal Ogrodnik Kowboj Czarodziej Bibliotekarz",
        "Falcon Knight Mermaid Baker Penguin King Scientist Ballerina Firefighter Dentist",
        "忍者 天使 看護師 船長 大工 魔女 宇宙人 少女 画家 発明家"
    )
    private val scenes = listOf(
        "naprawia latarnię morską|odbudowa latarni morskiej",
        "szuka zaginionego psa|poszukiwania zaginionego psa",
        "wygrywa zawody w łucznictwie|zwycięstwo w turnieju łuczniczym",
        "uczy się piec chleb|nauka pieczenia chleba",
        "zostaje burmistrzem miasta|nowy burmistrz miasta",
        "buduje łódź podwodną|budowa łodzi podwodnej",
        "odkrywa starożytny grobowiec|odkrycie starożytnego grobowca",
        "zbiera grzyby w lesie|wyprawa do lasu na grzyby",
        "gra na flecie w orkiestrze|flet i występ z orkiestrą",
        "przemierza pustynię na wielbłądzie|podróż wielbłądem przez pustynię",
        "uncovers a buried spaceship|a spaceship found underground",
        "teaches a parrot to sing|singing lessons for a parrot",
        "saves a village from a flood|rescue during a village flood",
        "makes chocolate for a wedding|wedding chocolate maker",
        "runs a mountain hotel|manager of a hotel in the mountains",
        "visits a haunted hospital|a hospital full of ghosts",
        "repairs an old motorcycle|fixing a vintage motorcycle",
        "climbs an icy waterfall|climbing a frozen waterfall",
        "performs magic on a train|a magic show aboard a train",
        "paints a blue elephant|painting of a blue elephant",
        "が月面に基地を作る|月の基地を建設",
        "が海辺で貝殻を集める|砂浜の貝殻集め",
        "が動物園から象を救う|動物園の象を救出",
        "が学校で英語を教える|学校の英語教師",
        "が雪山で遭難する|雪山の遭難事件",
        "が魔法の鏡を壊す|壊れた魔法の鏡",
        "が寿司屋を開く|寿司店を開業",
        "が宇宙船を操縦する|宇宙船の操縦士",
        "が人魚と友達になる|人魚との友情",
        "が桜の木を植える|桜の植樹"
    )
    fun pair(i: Int): Pair<String,String> {
        val hero=heroes[i/100].split(' ')[i%10]
        val (story,question)=scenes[i/10].split('|')
        return (hero + (if (i>=200) "" else " ") + story) to "$hero — $question"
    }
}
