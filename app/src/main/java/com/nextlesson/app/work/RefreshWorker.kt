package com.nextlesson.app.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.nextlesson.app.data.AufgabenStore
import com.nextlesson.app.data.alsBlockPlan
import com.nextlesson.app.data.alsBloecke
import com.nextlesson.app.data.CredentialsStore
import com.nextlesson.app.data.PlanKlausur
import com.nextlesson.app.data.Aenderung
import com.nextlesson.app.data.AenderungsVerlauf
import com.nextlesson.app.data.Freizeit
import com.nextlesson.app.data.FreundFreiTracker
import com.nextlesson.app.data.FreundeStore
import com.nextlesson.app.data.AenderungsTracker
import com.nextlesson.app.data.BenachrichtigungsEinstellungen
import com.nextlesson.app.data.IndiwareRepository
import com.nextlesson.app.data.KursSelectionStore
import com.nextlesson.app.data.NaechsteStundeErgebnis
import com.nextlesson.app.data.PlanResult
import com.nextlesson.app.data.Quelle
import com.nextlesson.app.data.TagesPlan
import com.nextlesson.app.data.WidgetDataStore
import com.nextlesson.app.widget.NextLessonWidgetReceiver
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Läuft regelmäßig im Hintergrund und erledigt zwei Dinge in einem Durchgang:
 *
 *  1. Änderungs-Überwachung: vergleicht heute + die nächsten Tage mit dem zuletzt bekannten
 *     Stand und benachrichtigt NUR bei neuen Änderungen in den gewählten Kursen.
 *  2. Widget-Daten: schreibt die nächste anstehende Stunde – nach Schulschluss die erste
 *     Stunde des nächsten Schultags.
 *
 * Jeder Tag wird dabei nur einmal vom Server geholt.
 */
class RefreshWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val credentialsStore = CredentialsStore(applicationContext)
        val kursSelectionStore = KursSelectionStore(applicationContext)
        val widgetDataStore = WidgetDataStore(applicationContext)
        val aenderungsTracker = AenderungsTracker(applicationContext)
        val gemeldeteArten = BenachrichtigungsEinstellungen(applicationContext).aktiveArten()

        suspend fun hinweisSchreiben(nachricht: String) {
            widgetDataStore.speichern(null, "", null, nachricht)
            NextLessonWidgetReceiver.alleWidgetsAktualisieren(applicationContext)
        }

        val creds = credentialsStore.laden() ?: run {
            hinweisSchreiben("Zugangsdaten in der App eintragen")
            return Result.success()
        }

        val kurse = kursSelectionStore.laden()
        if (kurse.isEmpty()) {
            hinweisSchreiben("Kurse in der App auswählen")
            return Result.success()
        }

        val heute = LocalDate.now()
        val jetzt = LocalTime.now()
        aenderungsTracker.aufraeumen(heute)
        val freundFreiTracker = FreundFreiTracker(applicationContext)
        freundFreiTracker.aufraeumen(heute)
        val freundFreiAn = BenachrichtigungsEinstellungen(applicationContext).freundFrei
        // Der Stand wird auch bei abgeschalteter Meldung mitgeführt – beim Einschalten kommt so
        // keine Flut alter "neuer" Freistunden (wie beim AenderungsTracker).
        val freunde = FreundeStore(applicationContext).freunde.value
        val repository = IndiwareRepository(applicationContext)
        repository.aufraeumen()

        // Heute + die nächsten Tage – anzahl = 7 stellt sicher, dass man am Wochenende
        // (Freitagabend) bereits den Entfall für Montagmorgen sieht.
        // Stundenwechsel-Läufe (NUR_GESPEICHERT) zeichnen nur das Widget neu – ohne Netz. Fehlt
        // der gespeicherte Plan, wird doch normal geladen.
        val gespeichert = if (inputData.getBoolean(NUR_GESPEICHERT, false)) {
            repository.holeTageAusCache(creds, heute, anzahl = 7)
        } else {
            null
        }
        val tage = if (gespeichert != null && gespeichert.any { it.second is PlanResult.Success }) {
            gespeichert
        } else {
            repository.holeTage(creds, heute, anzahl = 7)
        }

        if (tage.any { it.second is PlanResult.AuthFehler }) {
            hinweisSchreiben("Login fehlgeschlagen")
            return Result.failure()
        }
        // Weder Netz noch Cache: Das Widget behält seinen letzten Stand (statt fälschlich
        // "Keine Stunden" zu zeigen), und WorkManager versucht es später erneut.
        if (tage.none { it.second is PlanResult.Success } &&
            tage.any { it.second is PlanResult.NetzwerkFehler }
        ) {
            return Result.retry()
        }

        var anzeige: Pair<LocalDate, NaechsteStundeErgebnis>? = null
        var anzeigePlan: TagesPlan? = null
        var anzeigeStundenText: String? = null
        var anzeigeGeprueftUm: Long = System.currentTimeMillis()
        var naechsteGrenzzeitMillis: Long = Long.MAX_VALUE
        val klausurenProTag = HashMap<LocalDate, List<PlanKlausur>>()
        val aenderungsVerlauf = AenderungsVerlauf(applicationContext)
        aenderungsVerlauf.aufraeumen()

        tage.forEach { (datum, ergebnis) ->
            val success = ergebnis as? PlanResult.Success ?: return@forEach
            val gesamt = success.plan
            val plan = gesamt.tagesplanFuer(kurse)

            // 1. Neue Änderungen (Ausfall, Vertretung, Raum) in den gewählten Kursen melden.
            //    Der Tracker merkt sich immer den vollen Stand; beim ersten Abruf eines Tages
            //    wird nur gespeichert. Nur bei frischen Serverdaten – ein Cache-Stand kann
            //    nichts Neues enthalten.
            if (success.aus == Quelle.NETZ) {
                val aktuell = Aenderung.von(plan.stunden)
                aenderungsVerlauf.vergleiche(datum, aktuell)
                val neu = aenderungsTracker.neueAenderungen(datum, aktuell)
                // Gemeldet wird nur, was eingeschaltet ist und noch bevorsteht.
                fun zeigen(a: Aenderung) = a.art in gemeldeteArten && a.nochRelevant(datum, heute, jetzt)
                val anzeigen = aktuell.filter(::zeigen)
                val neuAnzeigen = neu.filter(::zeigen)
                if (neuAnzeigen.isNotEmpty()) {
                    EntfallNotifier.melden(applicationContext, datum, anzeigen, neuAnzeigen)
                } else {
                    // Nichts Neues – aber eine schon sichtbare Meldung auf den aktuellen Stand
                    // bringen (zurückgenommen, vorbei), ohne erneut zu klingeln.
                    EntfallNotifier.nachziehen(applicationContext, datum, anzeigen)
                }

                // Klausuren aus dem Plan (nur eigene Kurse, da der Plan schon gefiltert ist).
                klausurenProTag[datum] = PlanKlausur.ausStunden(datum, plan.stunden)

                // Neue gemeinsame Freistunde mit einem Freund (z.B. weil bei ihm etwas ausfällt).
                // Nur rechnen, wenn sich der Plan dieses Tages oder die Auswahl geändert hat: Das
                // Filtern des Schulplans je Freund ist aufwendig, der Lauf kommt alle 15 Minuten.
                val tagesStand = "${gesamt.kopf.zeitstempel}|${kurse.hashCode()}|${freunde.map { it.id to it.kurse }.hashCode()}"
                if (freunde.isNotEmpty() && !freundFreiTracker.tagUnveraendert(datum, tagesStand)) {
                    freunde.forEach { f ->
                        val frei = Freizeit.gemeinsamFrei(plan, gesamt.tagesplanFuer(f.kurse), gesamt.zeitraster)
                        val stand = 31 * kurse.hashCode() + f.kurse.hashCode()
                        val neu = freundFreiTracker.neueBloecke(datum, f.id, stand, frei)
                            .filter { datum.isAfter(heute) || it.ende.isAfter(jetzt) }
                        if (freundFreiAn) FreundNotifier.melden(applicationContext, datum, f, neu)
                    }
                }
            }

            // 2. Erste passende Stunde für das Widget suchen.
            if (anzeige == null) {
                // Doppelstunden als ein Block (90 Min) zeigen, nicht in zwei 45-Minuten-Hälften.
                val blockPlan = plan.alsBlockPlan()
                val treffer = if (datum == heute) {
                    blockPlan.naechsteStunde(jetzt)
                } else {
                    blockPlan.ersteStunde()?.let { NaechsteStundeErgebnis(it, istVorschau = false) }
                }
                if (treffer != null) {
                    anzeige = datum to treffer
                    anzeigePlan = plan
                    anzeigeStundenText = plan.stunden.alsBloecke()
                        .firstOrNull { it.erste.stunde == treffer.lesson.stunde && it.erste.fach == treffer.lesson.fach }
                        ?.stundenKurz
                    anzeigeGeprueftUm = success.geprueftUm
                }
            }

            // 3. Grenzzeiten für punktgenaue Widget-Updates berechnen (nur für heute).
            if (datum == heute) {
                plan.stunden.filter { !it.entfaellt }.forEach { lesson ->
                    val b = lesson.beginn
                    val e = lesson.ende
                    val jetztMillis = System.currentTimeMillis()
                    fun millis(zeit: LocalTime): Long =
                        heute.atTime(zeit).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

                    // Beginn, Ende UND der Moment, ab dem die nächste Stunde schon als
                    // Vorschau erscheint (Ende minus Vorlauf) – sonst hinkt das Widget 5 Min nach.
                    listOfNotNull(b, e, e?.minusMinutes(TagesPlan.VORLAUF_MINUTEN))
                        .map { millis(it) }
                        .filter { it > jetztMillis }
                        .forEach { naechsteGrenzzeitMillis = minOf(naechsteGrenzzeitMillis, it) }
                }
            }
        }

        AufgabenStore(applicationContext).planKlausurenSynchronisieren(klausurenProTag)
        if (tage.any { (it.second as? PlanResult.Success)?.aus == Quelle.NETZ }) {
            HintergrundStatus.erfolgreichGeprueft(applicationContext)
        }

        val treffer = anzeige
        if (treffer == null) {
            widgetDataStore.speichern(null, "", null, "Keine Stunden in den nächsten Tagen")
        } else {
            widgetDataStore.speichern(
                ergebnis = treffer.second,
                klasse = anzeigePlan?.klasse.orEmpty(),
                datum = treffer.first,
                geprueftUm = anzeigeGeprueftUm,
                stundenText = anzeigeStundenText
            )
        }
        NextLessonWidgetReceiver.alleWidgetsAktualisieren(applicationContext)

        // Punktgenaues Update planen, damit das Widget beim Stundenwechsel sofort umspringt.
        if (naechsteGrenzzeitMillis != Long.MAX_VALUE) {
            val verzoegerung = naechsteGrenzzeitMillis - System.currentTimeMillis()
            // 1 Sekunde Puffer, damit die Zeit auch sicher um ist.
            RefreshScheduler.planePunktgenaueAktualisierung(applicationContext, verzoegerung + 1000)
        }

        return Result.success()
    }

    companion object {
        /** Eingabe: nur aus dem gespeicherten Plan arbeiten (Stundenwechsel), nicht ins Netz. */
        const val NUR_GESPEICHERT = "nur_gespeichert"
    }
}
