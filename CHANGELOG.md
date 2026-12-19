# Änderungsprotokoll

Alle nennenswerten Änderungen an Conversa. Format angelehnt an [Keep a Changelog](https://keepachangelog.com/de/1.1.0/).

## [1.5.0] – 2026-12-19 (Build 11)
Forward Secrecy als Option, Gruppenbeitritt nur mit geprüfter Kette, Kontoumzug für ältere Konten und alle offenen
Härtungen aus der Sicherheitsprüfung (N1–N7, N9, N10).

> **Noch nicht auf echten Handys getestet.** Diese Version wurde mit Unit-Tests und im Emulator (Android 17) gegen
> eine Testgegenstelle geprüft, aber noch nicht auf echten Geräten. Wenn etwas nicht funktioniert, bitte ein Issue
> öffnen: https://github.com/Eiji-der-Sonnige/Conversa/issues

> **Bitte alle Geräte und Kontakte aktualisieren.** Gruppeneinladungen aus 1.4.x werden nicht mehr angenommen,
> Mitglieder mit 1.4.x erfahren nicht, dass sie aus einer Gruppe entfernt wurden, und 1.4.x kennt die
> Umzugsmeldung nicht (die neue ID erscheint dort als Nachrichtenanfrage).

### Sicherheit
- **H2: Forward Secrecy (Double Ratchet, X3DH)** – neue Option „Forward Secrecy (nur ein Gerät)“, standardmäßig aus.
  Sind beide Seiten eingeschaltet, bekommt jede Nachricht einen eigenen, danach gelöschten Schlüssel. Wer die Option
  nutzt, veröffentlicht ein PreKey-Bundle (Kind 30078, d-Tag aus dem Schlüssel abgeleitet); Ausschalten zieht es
  zurück und stellt Kontakte per Steuernachricht wieder auf NIP-44 um. Eigene Kopien für weitere Geräte bleiben NIP-44.
- Signed PreKey wird wöchentlich erneuert (der vorherige bleibt eine Woche gültig), One-Time PreKeys werden
  zufällig gewählt, nach Gebrauch gelöscht und automatisch aufgefüllt. Wiederholt eingespielte
  Initialisierungsnachrichten werden abgelehnt.
- Entschlüsselung ist transaktional: Manipulierte Nachrichten können eine Session nicht beschädigen.
- Gleichzeitig begonnene Sessions werden eindeutig aufgelöst; verliert ein Gerät seine Session (z. B. Neuinstallation),
  wird automatisch eine neue begonnen.
- **M7: Gruppenbeitritt nur mit geprüfter Kette.** Wer einlädt, schickt die signierten Gruppenzustände ab dem letzten
  vom Gründer signierten mit; der Eingeladene prüft jeden Schritt nach den Gruppenregeln. Ein ehemaliges Mitglied
  ohne Admin-Rechte kann niemandem mehr eine gefälschte Fassung der Gruppe vorspielen. Einladungen ohne Nachweis
  (App-Version 1.4.x) werden **nicht mehr angenommen**. In Gruppen von vor diesem Update kann zunächst nur der
  Gründer einladen, bis er die Gruppe einmal ändert. Nach dem Entfernen ist eine erneute Einladung jetzt möglich.
- **N10: Entfernte erhalten keine Mitgliederliste mehr**, sondern nur die Meldung „entfernt“ (nur vom Gründer bzw.
  einem Admin angenommen, der einen entfernen darf). Hinweis: Mitglieder mit App 1.4.x erfahren so nicht mehr, dass
  sie entfernt wurden.
- **N3: Zeitstempel begrenzt.** Nachrichten mit Datum mehr als 10 Minuten in der Zukunft werden auf „jetzt“ gekürzt.
  In Gruppen werden Nachrichten Ehemaliger nur noch bis 2 Tage nach dem Austritt angenommen (vorher unbegrenzt
  rückdatierbar).
- **N4: Sperre nach Fehlversuchen bleibt bestehen**, auch nach einem Neustart der App (Anmeldung und 2FA).
- **Login-Sperre griff bei falschem Passwort nicht:** Ein falsches Passwort („unbekanntes Konto“) wurde nicht als
  Fehlversuch gezählt, nur Netzwerkfehler. Jetzt sperrt die App nach 5 falschen Versuchen 5 Minuten.
- **N6: Keine Logausgaben im Release** (Relay-Adressen, Fehlermeldungen waren per ADB im System-Log lesbar).
- **N9: STUN-Server einstellbar und abschaltbar** (Anruf-Einstellungen). Leer = kein STUN; Datenschutzhinweise ergänzt.
- **N2: Signaturen und Schlüsselaustausch mit libsecp256k1** (Bitcoin Core, über ACINQ secp256k1-kmp 0.26.0) statt
  eigener BigInteger-Arithmetik. Alles, was den privaten Schlüssel berührt, läuft jetzt konstantzeitig (kein
  Timing-Seitenkanal). Identitäten, Signaturen und NIP-44-Schlüssel bleiben bitgenau gleich (Vergleichstest gegen die
  alte Fassung). Die APK wird je Prozessortyp etwa 0,5–1,5 MB größer.
- **N1: Geheimnisse kürzer und überschreibbar im Speicher.** Passwortfelder nutzen das sichere Textfeld von
  Compose (kein Kopieren, kein String-State, beim Verlassen geleert); Passwortprüfung und Schlüsselableitung arbeiten
  auf Zeichen- bzw. Byte-Puffern, die danach überschrieben werden. Die gespeicherte Sitzung ist binär statt JSON mit
  Hex-String (wird beim ersten Start automatisch umgestellt). Beim Abmelden wird der private Schlüssel überschrieben.
  Grenze: Android und die Tastatur halten Eingaben teils selbst als String; das lässt sich aus der App nicht verhindern.
- **N7: Keine unverschlüsselten Zwischendateien mehr.** Sprachnachrichten werden in eine anonyme Datei im
  Arbeitsspeicher aufgenommen (memfd), Videos und Sprachnachrichten werden direkt aus dem Speicher abgespielt. Vorher
  lagen Aufnahme bzw. entschlüsseltes Medium bis zum Senden/Abspielen (nach einem Absturz bis zum nächsten Start) im
  App-Cache. Reste älterer Versionen werden beim Start gelöscht. Neuer, schlichter Videoplayer statt VideoView.
- **N5: Verlauf wird in Blöcken gespeichert.** Bisher wurde bei jeder neuen Nachricht (und jede Minute) der gesamte
  Verlauf aller Chats als eine Datei neu verschlüsselt geschrieben – ein Kontakt mit sehr vielen Nachrichten kostete
  so Akku und Speicherzugriffe. Jetzt liegt jeder Chat in verschlüsselten Blöcken von im Mittel 256 Nachrichten
  (höchstens 1024); geschrieben werden nur geänderte Blöcke. Die Blockgrenzen ergeben sich aus einem geräteeigenen,
  geheimen Salz, Dateinamen verraten keinen Kontakt. Bestehende Verläufe werden beim ersten Start umgestellt.
- **H1 für bestehende Konten: Kontoumzug auf eine neue ID** (Einstellungen → Kontosicherheit). Die ID eines Kontos
  entsteht aus Benutzername und Passwort; bei Konten von vor 1.4 (ältere Schlüsselableitung) oder mit schwachem
  Passwort lässt sie sich offline angreifen, und das lässt sich nur mit einer neuen ID beheben. Der Umzug erzeugt eine
  neue ID mit neuem, geprüftem Passwort und der stärkeren Ableitung (V2). Kontakte bekommen eine Meldung, die von
  alter und neuer ID signiert ist, und übernehmen den Umzug per Bestätigung im Chat (nicht automatisch – sonst könnte
  jemand mit dem geknackten alten Schlüssel Kontakte umlenken). Verlauf, Kontakte und Einstellungen bleiben;
  die alte ID liegt verschlüsselt im neuen Konto-Event, damit Nachrichten an sie weiter ankommen und bestehende
  Gruppen weiterlaufen (dort bleibt man mit der alten ID Mitglied, neue Gruppen nutzen die neue). Eine Anmeldung mit
  den alten Zugangsdaten weist auf den Umzug hin.
  Übernommene Umzüge gelten auf allen Geräten; ältere Nachrichten der alten ID landen im neuen Chat. Die
  Einstellungen zeigen nach der Anmeldung, welche Schlüsselableitung ein Konto nutzt. Hinweis: App-Version 1.4.x kennt
  die Umzugsmeldung nicht, dort erscheint die neue ID als Nachrichtenanfrage.

### Verbessert
- Ratchet-States und PreKeys liegen im Empfangs-Tier (Hintergrundempfang bei gesperrtem Gerät) und werden beim
  Abmelden gelöscht. Bei gesperrtem Gerät entschlüsselte Ratchet-Nachrichten werden zusätzlich gepuffert.
- Beim Abmelden wird das PreKey-Bundle zurückgezogen und Kontakte werden umgestellt.
- Datenschutzhinweise (DE/EN) um das PreKey-Bundle und die lokalen Session-Daten ergänzt.
- Texte in Chat und 2FA-Einrichtung über `LocalResources` (Lint-Fehler behoben, korrekt bei Sprachwechsel).

### Behoben
- **QR-Code der Kontakt-ID war bei etwa 0,3–1 % der Konten für den Scanner nicht lesbar** (zufällige Datenmuster
  ähnelten den Suchmarkierungen). Die App prüft ihren QR-Code jetzt selbst und wählt bei Bedarf ein anderes
  Füllmuster; der Inhalt bleibt gleich. Test mit 300 zufälligen IDs statt einer (der alte Test schlug deshalb
  gelegentlich fehl).

### Getestet (Emulator, Android 17, Release-Build, Gegenstelle per `DrProbe`)
- Bundle wird beim Einschalten veröffentlicht (50 One-Time PreKeys), beim Ausschalten zurückgezogen
- Erste Nachricht der Gegenstelle (X3DH) kommt als Nachrichtenanfrage an; Antworten in beide Richtungen per Ratchet,
  Lesebestätigung per Ratchet
- Ausschalten: Steuernachricht „off“ per Ratchet, danach wieder NIP-44
- M7: Einladung mit gültiger Kette (auch vom Einladenden weitergeleitet) erscheint; Fälschung durch ein Mitglied
  ohne Admin-Rechte und Einladung ohne Kette (wie 1.4.x) erscheinen nicht; App als Admin schickt die Kette ab dem
  Gründer-Anker mit, die Gegenstelle kann sie prüfen
- N10: Entfernte Gegenstelle erhält nur die Meldung, keinen Zustand; Meldung vom Gründer setzt „kein Mitglied mehr“,
  gefälschte Meldung eines einfachen Mitglieds wird ignoriert
- N9: STUN-Liste ändern und leeren bleibt nach Neustart erhalten
- N4/Login: nach 5 falschen Passwörtern Sperre, die auch nach Neustart der App bestehen bleibt
- N2: Nachrichten in beide Richtungen (NIP-44 und Double Ratchet) mit libsecp256k1, Konto anlegen und anmelden
- N1: Update mit bestehender Sitzung (Umstellung auf `session.bin`), Neustart, Geräte-Neustart, Ab- und Anmelden
- N7: Sprachnachricht aufnehmen (memfd), senden und abspielen, Video abspielen – ohne Datei im Cache
- N5: bestehender Verlauf wird in Blöcke umgestellt und ist nach einem Neustart ohne Netz vollständig da
- Kontoumzug: Meldung kommt mit gültiger Signatur an; Nachrichten an alte und neue ID kommen an; Anmeldung mit den
  alten Zugangsdaten zeigt den Hinweis, mit den neuen sind frühere Schlüssel und Verlauf da; Übernahme eines Umzugs
  (auch zweimal hintereinander) und auf einem frischen Gerät; Gruppeneinladung an alte und neue ID, Absender stimmen

## [1.4.1] – 2026-11-29 (Build 10)
Sicherheitsupdate: zufällige Zeitstempel für Lesebestätigungen/Anrufsignale, Medien-Laden über eigene Blossom-Server,
2FA-Warnung vor otpauth-Link, Zwei-Tier-Keystore, Passwort-Warnung, Login-Versuch-Begrenzung (5 Versuche → 5 Min. Sperre).

### Sicherheit
- **M3: Zufällige Zeitstempel** für Lesebestätigungen und Anrufsignale (±0–30 s Jitter). Relays können Nachrichtentypen
  nicht mehr am Zeitmuster erkennen.
- **M4: Medien zuerst über eigene Blossom-Server** laden, bevor auf den Server des Absenders zurückgegriffen wird.
  Neue Option „Medien automatisch laden“ (Aus = manuelles Tippen zum Laden, Standard: Aus).
- **M5: 2FA-Warnung** vor dem Öffnen des otpauth://-Links. Nutzer wählt die Authenticator-App explizit aus.
- **M6: Zwei-Tier-Keystore** — `PROTECTED` (StrongBox, Entsperrung nötig) für Secrets, `RECEIVE` für
  Hintergrundempfang ohne Entsperrung.
- **H1: Schwachpasswort-Warnung** bei Anmeldung mit V1-Konten (Argon2id 32 MB, 1 Durchlauf).
  „Unbekanntes Konto“ bei falschem Passwort (kein User-Enumeration).
- **Login-Versuch-Begrenzung:** 5 fehlgeschlagene Versuche → 5 Minuten Sperre mit Countdown im UI
  (nur für bestehende Konten, neue Konten nutzen V2 mit stärkerem KDF).

### Verbessert
- Pending-Write-Queue in `SecureFiles` für atomare Schreibvorgänge und Migration Legacy → CV-Format.

### Getestet (Emulator, Android 17, Release-Build)
- Anmeldung V1: Warnung erscheint, Anmeldung funktioniert; 5× falsches PW → 5 Min. Sperre mit Countdown
- Anmeldung V2: keine Warnung, strengere PW-Prüfung bei Neuanmeldung
- Hintergrundempfang funktioniert mit RECEIVE-Key ohne Entsperrung
- Medien laden erst von eigenem Blossom-Server, Fallback auf Absender-Server
- 2FA: Warnung vor otpauth-Link, App-Auswahl funktioniert

## [1.4.0] – 2026-11-28 (Build 9)
Gruppenchats, Dateien, QR-Scanner, englische Oberfläche und eine viel kleinere APK.
Gruppenchats funktionieren nur, wenn **alle** Mitglieder 1.4.0 nutzen.

### Neu
- **Gruppenchats:** „+“ → „Gruppe erstellen“. Bis 32 Mitglieder und 5 Admins. Admins laden per Nutzer-ID oder
  aus den Kontakten ein, entfernen Mitglieder, ernennen Admins, benennen um und löschen die Gruppe für alle. Nur der
  Ersteller kann Admins absetzen; den Ersteller kann niemand entfernen. Vor dem Beitritt muss ein Hinweis bestätigt
  werden (Löschen nur durch Admins, keine Löschgarantie im dezentralen Netz).
  - Verschlüsselung nach NIP-17: jede Nachricht einzeln für jedes aktuelle Mitglied. Entfernte erhalten ab sofort
    nichts Neues mehr; Relays sehen weder Gruppe noch Mitgliederliste.
  - Jede Änderung ist ein signiertes Event mit Folgenummer; jedes Gerät prüft die Rechte selbst.
- **Dateien beliebigen Typs** senden und empfangen. Empfangene Dateien werden nie automatisch geöffnet, sondern nur
  auf Wunsch (mit Warnhinweis) an einem selbst gewählten Ort gespeichert; Dateinamen werden bereinigt.
- **QR-Scanner** zum Hinzufügen von Kontakten und Einladen in Gruppen (Auswertung nur auf dem Gerät).
- **Chat-Menü in der Chatliste:** lange drücken → „Chat umbenennen“ (nur lokal, wird nie gesendet) oder
  „Chat löschen“ (mit Sicherheitsabfrage, entfernt auch zwischengespeicherte Medien).
- **Blockieren** und **Spam-Schutz:** höchstens 30 offene Nachrichtenanfragen mit je 20 Nachrichten,
  höchstens 10 offene Gruppeneinladungen; blockierte Absender verwaltbar unter Einstellungen.
- **Englische Oberfläche** (folgt der Systemsprache), englische README und Rechtstexte (deutsche Fassung maßgeblich).
- **Besserer Schutz neuer Konten gegen Passwort-Raten:** stärkere Schlüsselableitung (Argon2id 128 MB, 4 Durchläufe,
  etwa 2,7-mal so teuer) und strengere Passwortprüfung (keine Wort+Jahreszahl-Muster, Folgen, Wiederholungen oder den
  Benutzernamen; Passphrasen ab 20 Zeichen erlaubt). **Bestehende Konten bleiben unverändert** und funktionieren wie bisher.

### Verbessert
- **APK pro Prozessortyp:** ca. 22 MB (arm64) statt 96 MB; zusätzlich eine Universal-APK.
- **Schnellere Wiederverbindung:** ausgefallene Relays werden im Vordergrund nach 1, 2, 4, 8 s und dann alle 10 s
  erneut versucht (vorher bis 60 s), beim Öffnen der App sofort.
- Warnung vor Anrufen mit Tor ohne TURN-Server (Anrufe laufen nicht über Tor).
- Kopierte Nachrichten werden als vertraulich markiert.
- Abhängigkeiten aktualisiert: Bouncy Castle 1.87, OkHttp 4.12.1, Stream WebRTC 1.3.10.

### Getestet (zwei Emulatoren, Android 17, Release-Build)
- Gruppe erstellen, Einladung mit Hinweis annehmen, Nachrichten in beide Richtungen, Admin ernennen, Ersteller
  nicht entfernbar, Mitglied entfernen (keine Eingabe mehr), verlassen; Neuanmeldung stellt Gruppen korrekt wieder
  her, verlassene Gruppen bleiben weg
- Chat lokal umbenennen und löschen; englische Oberfläche
- Neuanmeldung mit Bouncy Castle 1.87 ergibt dieselbe Identität; Videoanruf mit WebRTC 1.3.10
- Bestehendes Konto meldet sich unverändert an; neues Konto (V2) anlegen, „Sommer2026!!“ wird abgelehnt,
  Neuanmeldung findet dieselbe Kontakt-ID
- QR-Scanner öffnet die Kamera (Auslesen per Unit-Test geprüft)

## [1.3.0] – 2026-11-27 (Build 8)
Neue Funktionen: Sprachnachrichten, Löschen, Lesebestätigungen und Empfang im Hintergrund.
„Für alle löschen“ und Lesebestätigungen funktionieren nur, wenn **beide** Gesprächspartner 1.3.0 nutzen.

### Neu
- **Sprachnachrichten:** Bei leerem Textfeld erscheint ein Mikrofon. Aufnahme bis 5 Minuten, verwerfen oder
  senden; Wiedergabe mit Fortschrittsbalken und Längenanzeige. Verschlüsselt wie Bilder (AES-256-GCM).
- **Nachrichten löschen:** Lange auf eine Nachricht tippen → „Für mich löschen“ (auf allen eigenen Geräten,
  auch nach Neuanmeldung) oder bei eigenen Nachrichten „Für alle löschen“. Niemand kann fremde Nachrichten
  beim anderen löschen. Außerdem „Text kopieren“.
- **Zustellstatus:** ✓ übermittelt, ✓✓ (blau) gelesen. Lesebestätigungen lassen sich abschalten; dann sieht
  man auch die der anderen nicht. An Nachrichtenanfragen werden nie Bestätigungen gesendet.
- **Ungelesen-Zähler** in der Chatliste.
- **Im Hintergrund empfangen (optional, Einstellungen):** Conversa bleibt mit den Relays verbunden, auch
  wenn die App geschlossen ist oder das Handy im Standby liegt, und startet nach einem Neustart des Handys
  oder einem Update wieder. Kein Google-Dienst. Vor dem Einschalten erklärt die App den Akkuverbrauch
  (Schätzung 1–5 % pro Tag). Optional lässt sich die Akku-Optimierung ausschalten.
- **Eingehende Anrufe** klingeln jetzt auch, wenn die App im Hintergrund ist, und öffnen bei ausgeschaltetem
  Bildschirm den Anrufbildschirm (Benachrichtigung mit „Öffnen“ und „Ablehnen“).

### Verbessert
- Verbindungsprüfung gebündelt für alle Relays (spart Akku), im Hintergrund seltener; nach einem
  Netzwechsel (WLAN ↔ Mobilfunk) wird sofort neu verbunden.
- Nach einer Neuverbindung wird nicht mehr der komplette Verlauf erneut angefordert.

### Korrigiert
- Eine als fehlgeschlagen (⚠) markierte Nachricht, die doch noch zugestellt wurde, wechselt jetzt auf ✓.
  „Erneut senden“ erzeugt keine Duplikate mehr.
- Ein erneut synchronisierter Verlauf setzt den Status nicht mehr zurück.
- Anrufsignale oder andere Steuerdaten von Unbekannten legen keine leere Nachrichtenanfrage mehr an.
- Beim Start eines Anrufs mit offener Tastatur verdeckte diese die Anrufknöpfe.
- Eingehende Anrufe blieben unbemerkt, wenn die App im Hintergrund war.

### Getestet (zwei Emulatoren, Android 17)
- Update von 1.2.1 auf 1.3.0 (Release-Build): Sitzung und 2FA-Abfrage bleiben erhalten
- ✓ beim Senden, ✓✓ sobald der Empfänger den Chat öffnet; Ungelesen-Zähler
- Sprachnachricht aufnehmen, senden, beim Empfänger abspielen (stumme Aufnahme, Emulator ohne Mikrofon)
- „Für alle löschen“ entfernt die Nachricht auf beiden Seiten; „Für mich löschen“ nur lokal; beides bleibt
  nach App-Neustart und nach Ab- und Neuanmeldung gelöscht; ✓✓ bleibt nach Neustart erhalten
- Hintergrundempfang: App geschlossen, Bildschirm aus, Doze-Tiefschlaf erzwungen → Nachricht löst
  Benachrichtigung aus; Anruf weckt das Gerät und zeigt den Anrufbildschirm, Gespräch kommt zustande
- Hintergrunddienst startet nach App-Update von selbst wieder

## [1.2.3] – 2026-11-22 (Build 7)
Anrufe repariert. Aktualisieren wird empfohlen – **beide Gesprächspartner** brauchen 1.2.3.

### Korrigiert
- **Sprach- und Videoanrufe funktionierten nicht:** Der Anrufer legte sofort wieder auf, beim
  Angerufenen blieb der Anruf nach dem Annehmen bei „Verbinde…“ hängen. Ursache: Kam das Anrufsignal
  gleichzeitig von mehreren Relays an, wurde es doppelt verarbeitet und die zweite Kopie mit „besetzt“
  beantwortet. Die Duplikatprüfung ist jetzt threadsicher, doppelte Angebote werden ignoriert.
- Verbindungsdaten (ICE-Kandidaten), die vor dem Anrufangebot ankommen, gehen nicht mehr verloren.
- Kommt nach dem Annehmen innerhalb von 30 Sekunden keine Verbindung zustande, wird der Anruf beendet
  statt endlos „Verbinde…“ anzuzeigen.
- Anrufsignale und Zeitstempel nutzen die mit den Relays abgeglichene Uhrzeit; eine falsch gehende
  Handy-Uhr verhindert keine Anrufe mehr (Toleranz ±90 Sekunden).

### Getestet (zwei Emulatoren gleichzeitig, Android 17, Release-Build)
- Sprachanruf A → B und Videoanruf B → A: Verbindung kommt zustande und bleibt stabil (über 40 Sekunden)
- Auflegen durch Anrufer oder Angerufenen beendet den Anruf auf beiden Seiten
- Abbrechen während des Klingelns und Ablehnen funktionieren

## [1.2.2] – 2026-11-22 (Build 6)
Sicherheitsupdate. Aktualisieren wird empfohlen.

### Sicherheit
- **2FA ließ sich überspringen:** Ein Login auf einem neuen Gerät ohne Relay-Verbindung (z. B. im
  Flugmodus) fragte keinen 2FA-Code ab. Ohne Antwort eines Relays wird die Anmeldung jetzt abgebrochen.
- **Datenverlust:** „Konto erstellen“ mit bestehenden Zugangsdaten konnte bei langsamer Verbindung das
  Konto (Kontakte, 2FA) mit einem leeren überschreiben. Behoben (gleiche Ursache wie oben).
- Empfangene Mediendaten werden geprüft (Prüfsumme, Schlüssel, Nonce, HTTPS). Verhindert u. a.
  Pfadmanipulation im Cache.
- Downloads sind auf 50 MB begrenzt (Schutz vor Speicherüberlauf durch manipulierte Links).
- Bilder aus Nachrichtenanfragen unbekannter Absender werden erst nach Tippen geladen (sonst IP-Leck an
  einen vom Absender gewählten Server).
- Mit Tor und eingetragenem TURN-Server laufen Anrufe automatisch nur über TURN.

### Korrigiert
- Sehr lange Nachrichten (z. B. viele nicht-lateinische Zeichen) blieben dauerhaft auf „wird gesendet“
  hängen. Sie werden jetzt mit einer Meldung abgelehnt.

### Dokumentation
- Grenzen der 2FA und das Risiko von Offline-Rateangriffen werden offen beschrieben (README,
  Dokumentation, Nutzungsbedingungen). Datenschutzhinweise ergänzt um das Laden empfangener Medien.

### Getestet (Emulator, Android 17, Release-Build)
- Update über 1.2.1 (gleiche Signatur), Daten und 2FA bleiben erhalten
- Anmeldung ohne Internet (Flugmodus) wird abgebrochen statt 2FA zu überspringen; online Anmeldung
  inkl. 2FA in ca. 4 Sekunden
- „Konto erstellen“ mit bestehenden Zugangsdaten erkennt das Konto, fragt 2FA ab und überschreibt nichts
- Text zwischen zwei Konten, sehr lange Nachrichten (20.000 Zeichen), Bild wird nach Neuanmeldung wieder
  geladen, Wiederherstellung von Kontakten und Verlauf

## [1.2.1] – 2026-11-21 (Build 5)
### Korrigiert
- **Absturz beim Start** der Release-Version (v1.2.0) behoben: Die teilweise R8-Optimierung machte
  Kotlin-Klassen unzugänglich (`IllegalAccessError`). Die Optimierung ist für Release-Builds abgeschaltet.
- **Bilder/Videos senden** schlug fehl: Die bisherigen Medien-Server lehnen verschlüsselte Dateien ab
  (HTTP 415). Neue Voreinstellung: `nostr.download`, `blossom.yakihonne.com`, `files.sovbit.host`;
  alte Voreinstellungen werden automatisch ersetzt. Fehlermeldungen nennen nun alle Server.
- **2FA-Code abgelehnt** bei falsch gehender Geräteuhr: Conversa gleicht die Uhr jetzt mit der Zeit der
  Relays ab und zeigt die erkannte Abweichung an.
- Copyright-Vermerk von Bouncy Castle wortgetreu nach der offiziellen Lizenz von Version 1.80 („2000-2023“)
- Automatischer Build (GitHub Actions) repariert

### Geändert
- Screenshot-Schutz nur noch in Release-Builds (Debug-Builds für automatisierte Tests)

### Getestet (Emulator, Android 17)
- Konto erstellen/anmelden, 2FA einrichten und abfragen (auch mit 5 Min. falscher Uhr), Text und Bild
  zwischen zwei Konten über Relays/Blossom, Nachrichtenanfrage annehmen, Wiederherstellung von Kontakten,
  2FA und Verlauf nach Neuinstallation, Videoanruf-Bildschirm mit Kamera

## [1.2.0] – 2026-11-21 (Build 4)
Erstes öffentliches Release auf GitHub.

### Hinzugefügt
- Nutzungsbedingungen und Datenschutzhinweise in der App; Zustimmung bei jeder Anmeldung
- Vollständige Open-Source-Lizenztexte in der App, inklusive aller in WebRTC enthaltenen Komponenten
- README, LICENSE (Apache 2.0), NOTICE, SECURITY.md, Issue-Vorlagen, automatischer Build (GitHub Actions)

### Geändert
- Paketname: `io.github.eiji_der_sonnige.conversa`
- Ausrichtung als nicht-kommerzielles Open-Source-Hobbyprojekt; Impressum entfernt
- Realistischere Formulierungen zu Anonymität und Sicherheit

## [1.1.0] – Build 2
- Neues App-Logo (adaptives Icon inkl. Monochrom-Variante), eigenes Benachrichtigungssymbol
- Info-Bereich in den Einstellungen (Version, Gerät, Sicherheitsinfos, Lizenzen)

## [1.0] – Build 1
- Anmeldung mit Benutzername und Passwort (Argon2id), Zwei-Faktor-Authentifizierung (TOTP)
- Ende-zu-Ende-verschlüsselte Text-, Bild- und Videonachrichten über Nostr (NIP-17/44/59) und Blossom
- Sprach- und Videoanrufe über WebRTC (Peer-to-Peer)
