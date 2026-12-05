// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

/**
 * The most common misspellings of English words, from the public lists of common misspellings (nothing personal): each pair is a string that is not a word and the word it
 * is a misspelling of. The language model alone is unsure about some of them ("recieve" is only 3 to 15 nats less likely than "receive", whatever the sentence), so
 * "Fix this message" treats these as sure: the pair is a candidate at a price of [PRICE] nats and is applied when the model does not clearly prefer the typed string
 * ([FixParams.knownTau]). A pair is used only when the typed string is not in the lexicon and the right word is.
 */
object KnownMisspellings {
    const val PRICE = 1.0

    val PAIRS: Map<String, String> = """
accomodate accommodate|acheive achieve|accross across|adress address|agressive aggressive|apparantly apparently|arguement argument|athiest atheist|basicly basically
beleive believe|belive believe|beutiful beautiful|begining beginning|beggining beginning|buisness business|calender calendar|camoflage camouflage|cemetary cemetery
collegue colleague|comming coming|commitee committee|completly completely|concious conscious|definately definitely|definatly definitely|definitly definitely
dissapear disappear|dissapoint disappoint|diffrent different|embarass embarrass|enviroment environment|existance existence|experiance experience|familar familiar
finaly finally|foriegn foreign|freind friend|freinds friends|goverment government|gaurd guard|grammer grammar|happend happened|harrass harass|immediatly immediately
independant independent|interupt interrupt|knowlege knowledge|lenght length|liason liaison|libary library|millenium millennium|neccessary necessary|necesary necessary
noticable noticeable|occured occurred|occurence occurrence|occassion occasion|peice piece|persistant persistent|posession possession|prefered preferred|publically publicly
realy really|recieve receive|recieved received|recieving receiving|refered referred|relevent relevant|religous religious|remeber remember|resistence resistance
rythm rhythm|seperate separate|seperately separately|succesful successful|succesfully successfully|supercede supersede|thier their|thrid third|tommorow tomorrow
tomorow tomorrow|tommorrow tomorrow|tounge tongue|truely truly|untill until|vaccum vacuum|wierd weird|writting writing|teh the|taht that|adn and|becuase because
becasue because|becuse because|whcih which|wich which
""".trim().split('\n', '|').flatMap { it.trim().split('|') }.filter { it.isNotBlank() }.associate { val p = it.trim().split(' '); p[0] to p[1] }
}
