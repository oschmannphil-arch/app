package com.nextlesson.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ParserLehrerTest {

    private fun lesson(lehrerEl: String, info: String = ""): Lesson {
        val xml = """<WplanVp><Kopf><zeitstempel>x</zeitstempel></Kopf><Klassen>
<Kl><Kurz>12/5</Kurz><Kurse><Ku><KKz>DEU1</KKz></Ku></Kurse><Pl>
<Std><St>1</St><Beginn>07:15</Beginn><Ende>08:00</Ende><Fa>DEU1</Fa>$lehrerEl<Ra>033</Ra><Nr></Nr><If>$info</If></Std>
</Pl></Kl></Klassen></WplanVp>"""
        return IndiwareXmlParser.parse(xml.byteInputStream(), "1")!!.klassen.single().stunden.single()
    }

    @Test
    fun lehrerMitAeUndFreiNamenBleibenErhalten() {
        // "Händel" enthält "änd", "Frei" und "Eva" sind Ausfall-Stichwörter – alles echte Namen.
        listOf("Händel", "Brändle", "Frei", "Eva").forEach { name ->
            val l = lesson("<Le>$name</Le>")
            assertEquals(name, l.lehrer)
            assertFalse("$name: kein Ausfall", l.entfaellt)
        }
    }

    @Test
    fun platzhalterWerdenLeer() {
        assertEquals("", lesson("""<Le LeAe="x">LeGeaendert</Le>""").lehrer)
        assertEquals("", lesson("<Le>LeAe</Le>").lehrer)
    }

    @Test
    fun stichwortImLehrerFeldBleibtAusfall() {
        assertEquals(true, lesson("<Le>Selbstständiges Arbeiten</Le>").entfaellt)
    }

    @Test
    fun entfallWendungenNurAlsGanzeWendung() {
        // Kein Ausfall: "kein" und "unterricht" bzw. "fällt" und "aus" stehen nur zufällig im Text.
        assertFalse(lesson("<Le>Mei</Le>", "Vertretungsunterricht, keine Pause").entfaellt)
        assertFalse(lesson("<Le>Mei</Le>", "Treffen fällt in die Pause, Hausaufgaben im Plan").entfaellt)
        // Echter Ausfall.
        assertEquals(true, lesson("<Le>Mei</Le>", "fällt heute aus").entfaellt)
        assertEquals(true, lesson("<Le>Mei</Le>", "Heute kein Unterricht").entfaellt)
        assertEquals(true, lesson("<Le>Mei</Le>", "entfällt").entfaellt)
    }

    private fun stundeMitListe(fach: String, info: String): Lesson {
        val xml = """<WplanVp><Kopf><zeitstempel>x</zeitstempel></Kopf><Klassen>
<Kl><Kurz>12/5</Kurz><Kurse><Ku><KKz>$fach</KKz></Ku></Kurse><Pl>
<Std><St>6</St><Beginn>11:45</Beginn><Ende>12:30</Ende><Fa>$fach</Fa><Le>Weis</Le><Ra>225</Ra><Nr></Nr><If>$info</If></Std>
</Pl></Kl></Klassen></WplanVp>"""
        return IndiwareXmlParser.parse(xml.byteInputStream(), "1")!!.klassen.single().stunden.single()
    }

    private val liste = "Ausgabe Leistungsnachweise 3. KHJ (Schüler, die zur Wannsee-Konferenz sind, erhalten ihn am Dienstag; " +
        "BIO1 Frau Petersen fällt aus; BIO2 Frau Braumann fällt aus; DEU1 Frau Gottschalt fällt aus; ENG4 Herr Pichottky fällt aus; MAT1 Herr Munser fällt aus"

    @Test
    fun ausgabeLeistungsnachweiseFaelltNichtAus() = assertFalse(stundeMitListe("KlSt", liste).entfaellt)

    @Test
    fun eigenerKursInDerListeFaelltWeiterhinAus() = assertEquals(true, stundeMitListe("DEU1", liste).entfaellt)

    @Test
    fun faelltAusOhneKursnamenGiltDerStundeSelbst() = assertEquals(true, stundeMitListe("MAT2", "fällt aus").entfaellt)
}
