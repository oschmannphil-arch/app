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

    private fun vertretung(le: String, info: String, fa: String = "DEU1"): Lesson {
        val xml = """<WplanVp><Kopf><zeitstempel>x</zeitstempel></Kopf><Klassen>
<Kl><Kurz>12/5</Kurz><Kurse><Ku><KKz>DEU1</KKz></Ku></Kurse><Pl>
<Std><St>3</St><Beginn>09:05</Beginn><Ende>09:50</Ende><Fa>$fa</Fa>$le<Ra>124</Ra><Nr></Nr><If>$info</If></Std>
</Pl></Kl></Klassen></WplanVp>"""
        return IndiwareXmlParser.parse(xml.byteInputStream(), "1")!!.klassen.single().stunden.single()
    }

    @Test
    fun faelltAusMitVertretungslehrkraftIstVertretung() {
        val l = vertretung("""<Le LeAe="Got">Weis</Le>""", "Frau Gottschalt fällt aus")
        assertFalse(l.entfaellt)
        assertEquals(LessonStatus.VERTRETUNG, l.status)
    }

    @Test
    fun aufgabenBeiDerVertretungSindKeinAusfall() =
        assertFalse(vertretung("""<Le LeAe="Got">Weis</Le>""", "Aufgaben bearbeiten").entfaellt)

    @Test
    fun harteZeichenBleibenAusfall() {
        assertEquals(true, vertretung("""<Le LeAe="Got">Weis</Le>""", "entfällt").entfaellt)
        assertEquals(true, vertretung("""<Le LeAe="Got">---</Le>""", "fällt aus").entfaellt)
        assertEquals(true, vertretung("""<Le LeAe="Got">Weis</Le>""", "Aufgaben in Moodle").entfaellt)
        assertEquals(true, vertretung("""<Le LeAe="Got">Weis</Le>""", "", "---").entfaellt)
    }

    @Test
    fun ohneVertretungslehrkraftBleibtFaelltAusEinAusfall() =
        assertEquals(true, vertretung("<Le>Got</Le>", "fällt aus").entfaellt)
}
