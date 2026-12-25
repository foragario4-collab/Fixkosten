# Organizer

Android-App (APK) als Organizer fürs Leben: Termine mit Erinnerung, Einnahmen, Fixkosten und Schulden.

- **Heute:** nächste Termine, fällige Zahlungen, Geld im Monat, Schulden auf einen Blick
- **Bestellungen:** was unterwegs ist, angekommen ist und zurückgeht – mit Bestell- und Sendungsnummern, Rückgabefrist und „Geld zurück“
- **Gedrückt halten:** erledigen, verschieben, als ausgefallen markieren – mit Verlauf aller erledigten Sachen
- **Navigation:** Termine mit Adresse haben einen Knopf, der direkt die Navigation startet
- **Ausgaben:** was man nebenbei ausgibt, nach Kategorien – „Bleibt übrig“ rechnet sie mit ein
- **Verträge & Fristen:** Kündigung, Garantie, Ausweis, Pickerl – mit Erinnerung vorher
- **Listen & Notizen:** Einkaufsliste, eigene Listen, Merkzettel
- **App-Sperre** mit Fingerabdruck oder Handy-PIN
- **Automatische Sicherung:** einmal am Tag in einen selbst gewählten Ordner
- **Paketverfolgung:** Stand von Post, DHL und UPS automatisch abfragen (DHL und UPS mit eigenem Schlüssel, der nur auf dem Handy bleibt)
- **Abos:** Kosten pro Monat und Jahr, Verlängerung, Kündigungsfrist, Testphase – mit Erinnerung vorher
- **Leiste:** links, rechts oder unten; an der Seite blendet sie sich nach dem Scrollen aus, drei Striche holen sie zurück; darübergleiten vergrößert die Symbole wie im Dock, lange halten verschiebt sie
- **Zeiten frei einstellbar:** Kündigungsfrist, Verlängerung, Wiederholung und Erinnerung per Drehrad
- **Feiertage:** Land auswählbar, mit Hinweis, ob und wie lange Geschäfte offen haben (genau für Österreich und Deutschland)
- **Projekte:** woran man dran ist und was man vorhat, mit Aufgaben zum Abhaken
- **Schnell-Eingabe:** einfach schreiben, z. B. „Morgen Termin 16 Uhr“ (offline, ohne KI-Modell)
- **Termine:** ganztägig oder mit Uhrzeit, wiederholend, Erinnerung als Mitteilung (auch nach Neustart)
- **Einnahmen:** einmalig, wöchentlich, alle 2 Wochen oder monatlich – Betrag pro Termin anpassbar
- **Schulden:** wer wem was schuldet, Fälligkeit, Teilzahlungen, beglichen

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
