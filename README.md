# Fixkosten

Android-App (APK) für monatliche Fixkosten: was wann abgebucht wird und ob es diesen Monat schon bezahlt ist.

- **Monat:** noch offener Betrag, Fortschritt, nächste Zahlung, Posten nach Überfällig / Offen / Erledigt – abhaken mit einem Tipp
- **Kalender:** Monatsansicht mit Punkten an den Abbuchungstagen, Summen pro Woche
- **Fixkosten:** alle Posten nach Kategorie, Kosten pro Monat, Jahr und Tag
- Abbuchungen (Lastschrift, Dauerauftrag) gelten am Fälligkeitstag automatisch als erledigt, Überweisungen bleiben offen bis zum Abhaken
- Intervalle monatlich, vierteljährlich, halbjährlich, jährlich; Betrag für einzelne Monate änderbar
- Einkommen eintragen → „Bleibt übrig“
- Hell / Dunkel / Automatisch, Sicherung als Text kopieren und einfügen
- Alle Daten bleiben nur auf dem Handy

## APK bauen
Jeder Push auf `main` baut die APK automatisch (GitHub Actions → „APK bauen“).
Die fertige APK liegt danach unter **Releases** (direkt am Handy herunterladbar).

Die App ist immer mit demselben Schlüssel (`keystore/release.jks`) signiert, damit Updates über die alte Version installiert werden können.
Die Versionsnummer zählt mit jedem Build hoch; die App prüft beim Start, ob es ein neueres Release gibt, und bietet das Update direkt an.

## Oberfläche
Die ganze Oberfläche steckt in `app/src/main/assets/index.html`.
