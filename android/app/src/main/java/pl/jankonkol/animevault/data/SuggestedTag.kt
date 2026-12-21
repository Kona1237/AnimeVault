package pl.jankonkol.animevault.data

internal enum class SuggestedTag(val label: String, val prompt: String) {
    SPORT("Sport", "Athletes train with a coach and compete in a sporting tournament, race or team match. Zawody, mecz, trening, drużyna, mistrzostwa."),
    MUSIC("Muzyka", "Musicians play instruments or sing in a band, perform a concert, compose and rehearse songs. Koncert, śpiew, zespół, instrumenty."),
    SPACE("Kosmos", "Astronauts and spaceships travel through outer space to stars, moons and distant planets. Kosmonauci, orbita, galaktyka i planety."),
    COOKING("Gotowanie", "A chef prepares food in the kitchen, bakes bread or serves a meal in a restaurant. Kucharz, kuchnia, przepis, pieczenie, dania."),
    MYSTERY("Zagadka", "Investigators solve a crime or mysterious disappearance by following clues, finding evidence and questioning suspects. Detektyw, śledztwo, tajemnica i poszlaki.")
}
