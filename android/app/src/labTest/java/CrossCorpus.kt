package pl.jankonkol.animevault

// Each line is a separate story premise in Polish, English and Japanese.
internal object CrossCorpus {
    private val heroes = """
smok|a dragon|竜
astronauta|an astronaut|宇宙飛行士
detektyw|a detective|探偵
kucharz|a chef|料理人
pianista|a pianist|ピアニスト
niedźwiedź|a bear|熊
robot|a robot|ロボット
samuraj|a samurai|侍
wampir|a vampire|吸血鬼
pirat|a pirate|海賊
""".trim().lines().map { it.split('|') }

    private val scenes = """
ratuje wieloryba z lodu|rescues a whale trapped in ice|氷に閉じ込められた鯨を救う
sadzi kwiaty na pustyni|plants flowers in a desert|砂漠に花を植える
buduje drewniany most nad rzeką|builds a wooden bridge over the river|川に木の橋を架ける
szuka skarbu w podwodnych ruinach|hunts for treasure in underwater ruins|海底遺跡で宝を探す
uczy dzieci gry w szachy|teaches children to play chess|子供にチェスを教える
naprawia zegar na wieży|repairs the clock on a tower|時計塔の時計を修理する
maluje portret królowej|paints a portrait of the queen|女王の肖像画を描く
podróżuje balonem nad Alpami|flies a balloon over the Alps|気球でアルプスを越える
odkrywa tajne przejście w bibliotece|discovers a hidden passage in the library|図書館で隠し通路を見つける
opiekuje się rannym orłem|takes care of an injured eagle|怪我をした鷲の世話をする
wygrywa wyścig motocyklowy|wins a motorcycle race|オートバイのレースで優勝する
otwiera kawiarnię dla kotów|opens a cat cafe|猫カフェを開く
próbuje uciec z więzienia|tries to escape from prison|刑務所から脱出しようとする
kręci film o dinozaurach|makes a movie about dinosaurs|恐竜の映画を撮る
odnajduje zaginioną siostrę|finds a missing sister|行方不明の妹を見つける
prowadzi nocny pociąg|drives a night train|夜行列車を運転する
wspina się na wulkan|climbs a volcano|火山に登る
projektuje suknię ślubną|designs a wedding dress|ウェディングドレスをデザインする
broni zamku przed armią duchów|defends a castle against an army of ghosts|幽霊の軍隊から城を守る
gra na skrzypcach w parku|plays violin in a park|公園でバイオリンを弾く
prowadzi szpital na wyspie|runs an island hospital|島で病院を経営する
zamienia kamienie w złoto|turns stones into gold|石を金に変える
organizuje festiwal fajerwerków|organizes a fireworks festival|花火大会を開催する
pisze list do przyszłości|writes a letter to the future|未来への手紙を書く
hoduje owce w górach|raises sheep in the mountains|山で羊を飼う
odkrywa planetę z dwoma słońcami|discovers a planet with two suns|太陽が二つある惑星を発見する
nurkuje w poszukiwaniu pereł|dives for pearls|真珠を求めて海に潜る
śni o latających rybach|dreams of flying fish|空飛ぶ魚の夢を見る
wyrusza na wyprawę na biegun północny|leads an expedition to the North Pole|北極への探検隊を率いる
tropi złodzieja diamentów|tracks a diamond thief|ダイヤモンド泥棒を追跡する
""".trim().lines().map { it.split('|') }

    fun phrase(i: Int, lang: Int) = heroes[i%10][lang] + (if (lang==2) "が" else " ") + scenes[i/10][lang]

    private val people = "cousin mayor dentist grocer actor architect student translator captain reporter designer neighbor gardener painter fisherman clerk accountant poet mayoral-candidate historian librarian traveler merchant singer farmer tailor teacher guide director botanist".split(" ")
    private val objects = "vase scarf booklet suitcase lamp blanket chair umbrella calendar mirror pendant ribbon envelope notebook jacket pillow basket oven newspaper candle carpet watch album doll bag pencil brush map postcard ring mug toy key".split(" ")
    private val places = "balcony cottage garage warehouse station airport harbor gallery hotel basement garden theater shop market cinema yard school stadium workshop cafe beach hotel-lobby studio attic tent staircase kitchen barn farmhouse supermarket".split(" ")
    fun background(i:Int) = "The ${people[i%30]} left a ${objects[i/30%33]} in the ${places[i/990]}."

    private val settings = listOf("At dawn","After graduation","On a snowy night","During summer","Before the holidays",
        "In a remote village","After a storm","One afternoon","On the weekend","In the capital")
    private val topics = listOf(
        "the goalkeeper wins a football match","a coach prepares her team for a volleyball tournament",
        "a young violinist joins the orchestra","a singer records songs for a new album",
        "astronauts explore a distant planet","a satellite maps the surface of the moon",
        "a baker teaches students a new bread recipe","a chef prepares soup in a restaurant",
        "a detective investigates a theft","the inspector uncovers a suspect's false alibi")
    fun tag(i:Int) = "${settings[i/10]}, ${topics[i%10]}."
}
