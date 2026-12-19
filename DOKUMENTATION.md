# Conversa – Dokumentation

**Version:** 1.5.0 (Build 11)
**Plattform:** Android 13 (API 33) bis aktuelle Android-Versionen (targetSdk 37)
**Stand:** 19.12.2026

Conversa ist ein dezentraler Messenger, der auf Anonymität und Ende-zu-Ende-Verschlüsselung ausgelegt
ist. Er unterstützt Text-, Bild-, Video- und Sprachnachrichten, Dateien, Gruppenchats sowie Sprach- und Videoanrufe. Conversa ist ein nicht-kommerzielles Open-Source-Hobbyprojekt (Apache License 2.0). Die Entwickler betreiben
keinen eigenen Server; für die Registrierung sind keine E-Mail-Adresse und keine Telefonnummer nötig.

> **Wichtiger Hinweis:** Vollständige Anonymität und absolute Sicherheit können nicht garantiert werden.
> Externe Relays, Medien- und STUN-Server sehen technisch bedingt Verbindungsdaten wie die IP-Adresse.
> Forward Secrecy gibt es nur als Option für 1:1-Chats, und die Software wurde mit Unit-Tests sowie auf Emulatoren
> und Geräten getestet, aber keinem unabhängigen Sicherheits-Audit unterzogen. Die Nutzung erfolgt auf
> eigenes Risiko. Details: [Abschnitt 17](#17-bekannte-einschränkungen) und [Abschnitt 21](#21-rechtliches).

---

## Inhaltsverzeichnis

1. [Funktionsübersicht](#1-funktionsübersicht)
2. [Bedienungsanleitung](#2-bedienungsanleitung)
3. [Architektur](#3-architektur)
4. [Projektstruktur](#4-projektstruktur)
5. [Identität & Anmeldung](#5-identität--anmeldung)
6. [Zwei-Faktor-Authentifizierung (2FA)](#6-zwei-faktor-authentifizierung-2fa)
7. [Kryptografie](#7-kryptografie)
8. [Netzwerk & Protokoll](#8-netzwerk--protokoll)
9. [Nachrichtenfluss](#9-nachrichtenfluss)
10. [Bilder, Videos & Sprachnachrichten](#10-bilder-videos--sprachnachrichten)
11. [Sprach- & Videoanrufe](#11-sprach---videoanrufe)
12. [Datenspeicherung](#12-datenspeicherung)
13. [Sicherheitsmaßnahmen](#13-sicherheitsmaßnahmen)
14. [Einstellungen](#14-einstellungen)
15. [Berechtigungen](#15-berechtigungen)
16. [Build, Tests & Entwicklung](#16-build-tests--entwicklung)
17. [Bekannte Einschränkungen](#17-bekannte-einschränkungen)
18. [Mögliche Erweiterungen](#18-mögliche-erweiterungen)
19. [Abhängigkeiten & Lizenzen](#19-abhängigkeiten--lizenzen)
20. [Versionshistorie](#20-versionshistorie)
21. [Rechtliches](#21-rechtliches)

---

## 1. Funktionsübersicht

| Funktion | Beschreibung |
|---|---|
| Anmeldung | Benutzername + Passwort; der Schlüssel wird lokal berechnet (kein Server) |
| 2FA | TOTP, kompatibel mit Google Authenticator; Abfrage bei Login und App-Start |
| Textchat | Ende-zu-Ende-verschlüsselt (NIP-44), Metadaten verborgen (Gift Wrap) |
| Forward Secrecy | Optional für 1:1-Chats (X3DH + Double Ratchet): jede Nachricht mit eigenem, danach gelöschtem Schlüssel, wenn beide Seiten die Option nutzen; nur ein Gerät pro Konto |
| Kontoumzug | Ältere oder schwach geschützte Konten ziehen auf eine neue ID mit neuem Passwort und stärkerer Schlüsselableitung um; Kontakte bestätigen den Umzug |
| Bilder, Videos & Dateien | Lokal mit AES-256-GCM verschlüsselt, bis 50 MB pro Datei; Dateien beliebigen Typs werden nie automatisch geöffnet |
| Gruppenchats | Bis 32 Mitglieder, bis 5 Admins; jede Nachricht einzeln für jedes Mitglied verschlüsselt (NIP-17); Admin-Rechte per Signatur geprüft |
| Sprachnachrichten | Aufnahme bis 5 Minuten (AAC), verschlüsselt wie Bilder; Wiedergabe mit Fortschrittsbalken |
| Löschen | Jede Nachricht „für mich“ oder (eigene) „für alle“ löschbar; gilt auch nach Neuanmeldung |
| Zustellstatus | ✓ übermittelt, ✓✓ gelesen (Lesebestätigungen abschaltbar, gegenseitig); Zähler für Ungelesenes |
| Hintergrundempfang | Optional: Verbindung bleibt auch bei geschlossener App und im Standby bestehen (ohne Google-Dienste) |
| Sprach- & Videoanrufe | WebRTC Peer-to-Peer, DTLS-SRTP-verschlüsselt |
| Dezentralität | Mehrere unabhängige Nostr-Relays; Medien auf Blossom-Servern (austauschbare Voreinstellungen, von Dritten betrieben) |
| Multi-Device | Gleiche Zugangsdaten = gleiches Konto; Verlauf und Kontakte werden synchronisiert, soweit die Relays sie speichern |
| Datensparsamkeit | Keine persönlichen Daten zur Registrierung; pseudonyme Kennung (öffentlicher Schlüssel); optional Tor (Orbot) und TURN-only-Anrufe zum Verbergen der IP-Adresse |
| Spam-Schutz | Unbekannte Absender erscheinen als „Nachrichtenanfrage“ (höchstens 30, je 20 Nachrichten); Anrufe erst nach Annahme; Absender blockieren; höchstens 10 offene Gruppeneinladungen |
| Chat-Menü | Lange auf einen Chat in der Liste drücken: umbenennen (nur lokal) oder löschen |
| Sprachen | Deutsch und Englisch, folgt der Systemsprache |
| Info & Rechtliches | Versionsnummer, Geräte- und Sicherheitsinfos, Nutzungsbedingungen, Datenschutzhinweise, vollständige Open-Source-Lizenztexte |

---

## 2. Bedienungsanleitung

### 2.1 Konto erstellen
1. App öffnen, Schalter **„Neues Konto erstellen“** aktivieren.
2. Benutzername (mind. 3 Zeichen) und Passwort eingeben und wiederholen.
   Passwortregeln: mindestens 12 Zeichen und mindestens 3 von 4 Zeichenklassen
   (Klein-, Großbuchstaben, Ziffern, Sonderzeichen; ab 20 Zeichen genügen 2). Leicht zu erratende Muster
   (Wort + Jahreszahl, Folgen, Benutzername) werden abgelehnt (siehe Abschnitt 5).
3. Nutzungsbedingungen und Datenschutzhinweise lesen und das Kästchen zur Bestätigung anhaken (wird auch bei jeder Anmeldung verlangt).
4. **„Konto erstellen“** tippen. Die Schlüsselberechnung dauert einige Sekunden.

> ⚠ **Das Passwort kann nicht zurückgesetzt werden.** Ohne Passwort ist das Konto unwiederbringlich verloren.

### 2.2 Anmelden (auch auf einem neuen Gerät)
Benutzername und Passwort eingeben, **„Anmelden“** tippen. Kontakte, 2FA-Einstellung und Nachrichtenverlauf
werden aus dem Netzwerk geladen (soweit die Relays sie noch speichern). Nach 5 falschen Versuchen sperrt die App
die Anmeldung für 5 Minuten, auch über einen Neustart hinweg. Ist das Konto umgezogen (Abschnitt 2.11), weist die
Anmeldung mit den alten Zugangsdaten darauf hin.

### 2.3 Kontakte hinzufügen
1. **Einstellungen → Deine Kontakt-ID**: eigene ID (`npub1…`) kopieren oder QR-Code zeigen.
2. Die andere Person tippt in der Chatliste auf **„+“ → „Kontakt hinzufügen“**, fügt die ID ein oder
   scannt den QR-Code (Scan-Symbol im Eingabefeld; das Kamerabild wird nur auf dem Gerät ausgewertet) und
   vergibt einen Namen.

### 2.4 Chatten
- Text eingeben und auf **Senden** tippen.
- **Büroklammer**: „Bild oder Video“ (Android-Fotoauswahl) oder „Datei“ (beliebiger Typ, Android-Dateiauswahl);
  keine Speicherberechtigung nötig. Empfangene Dateien werden nur auf Wunsch nach einem Warnhinweis an einem
  selbst gewählten Ort gespeichert, nie automatisch geöffnet.
- **Mikrofon** (erscheint, solange das Textfeld leer ist): Sprachnachricht aufnehmen. Während der Aufnahme
  läuft ein Zähler; **Papierkorb** verwirft, **Senden** verschickt sie. Nach 5 Minuten wird automatisch gesendet.
  Verlässt man die App während der Aufnahme, wird sie verworfen.
- Statusanzeige: 🕓 wird gesendet · ✓ übermittelt (von mindestens einem Relay angenommen) · ✓✓ (blau)
  gelesen · ⚠ fehlgeschlagen (antippen = erneut senden).
- **Lange auf eine Nachricht tippen**: Text kopieren oder löschen. „Für mich löschen“ entfernt sie auf
  allen eigenen Geräten, „Für alle löschen“ (nur eigene, bereits übermittelte Nachrichten) zusätzlich beim
  Gesprächspartner.
- In der Chatliste zeigt eine Zahl die ungelesenen Nachrichten.
- Menü (⋮): Kontakt umbenennen, Kontakt und Chat löschen oder **blockieren** (weitere Nachrichten, Anrufe und
  Anfragen werden ignoriert; aufheben unter Einstellungen → Blockiert).
- **Chatliste, lange auf einen Chat drücken:** „Chat umbenennen“ ändert nur den Anzeigenamen auf diesem Gerät
  (er wird nie gesendet, auch nicht verschlüsselt). „Chat löschen“ entfernt nach einer Sicherheitsabfrage alle
  Nachrichten und zwischengespeicherten Medien auf deinen Geräten (auch nach Neuanmeldung), optional samt Kontakt.

### 2.5 Anrufen
Im Chat auf **Hörer** (Sprachanruf) oder **Kamera** (Videoanruf) tippen. Während des Gesprächs stehen
Mikrofon, Kamera, Kamerawechsel, Lautsprecher und Auflegen zur Verfügung. Ein Anruf ohne Antwort endet nach 45 Sekunden.

### 2.6 2FA einrichten
**Einstellungen → Zwei-Faktor-Authentifizierung → „2FA aktivieren“**, dann QR-Code mit Google Authenticator
scannen (oder „In Authenticator-App öffnen“ bzw. den Schlüssel manuell eingeben) und den 6-stelligen Code bestätigen.

### 2.7 Im Hintergrund empfangen
**Einstellungen → Privatsphäre & Empfang → „Im Hintergrund verbunden bleiben“.** Vor dem Einschalten
erklärt ein Hinweis den Akkuverbrauch. Danach bleibt Conversa mit den Relays verbunden, auch wenn die App
geschlossen ist, das Handy im Standby liegt oder neu gestartet wurde. Android zeigt dafür einen dauerhaften
Hinweis „Conversa empfängt im Hintergrund“ an (in den Systemeinstellungen ausblendbar). Eingehende Anrufe
klingeln und öffnen den Anrufbildschirm.

Optional kann man Conversa von der Akku-Optimierung ausnehmen. Das ist vor allem bei Herstellern nötig,
die Hintergrund-Apps besonders aggressiv beenden (z. B. Xiaomi, Huawei, teils Samsung).

**Akkuverbrauch (Schätzung, nicht gemessen):** etwa 1–5 % pro Tag zusätzlich, abhängig von Gerät,
Netz (WLAN ist sparsamer als Mobilfunk) und Nachrichtenmenge. Ohne die Option kommen Nachrichten nur an,
solange die App geöffnet ist oder noch kurz im Hintergrund läuft.

### 2.8 Gruppenchats
- **Erstellen:** „+“ → „Gruppe erstellen“, Namen eingeben, Kontakte auswählen und/oder weitere Nutzer-IDs
  (npub, eine pro Zeile, auch per QR-Scan). Du wirst Ersteller und Admin.
- **Beitreten:** Eingeladene sehen die Gruppe als „Gruppeneinladung“. Vor dem Beitritt erscheint ein Hinweis,
  der bestätigt werden muss: Man kann die Inhalte nicht für andere löschen, das können nur die Admins (indem sie
  die Gruppe löschen), und Löschen ist im dezentralen Netz nicht überall garantiert. „Ablehnen“ verlässt die Gruppe.
- **Gruppeninfo** (Gruppensymbol oben rechts): Mitglieder mit Rollen. Admins können einladen, entfernen,
  zu Admins machen (höchstens 5), den Namen ändern und die Gruppe für alle löschen. Nur der Ersteller kann
  anderen Admins die Rechte entziehen oder Admins entfernen; den Ersteller kann niemand entfernen. Jeder kann
  die Gruppe verlassen (außer dem Ersteller, der sie nur löschen kann) und Admins können ihre Rechte abgeben.
- In Gruppen gibt es keine Lesebestätigungen und kein „Für alle löschen“ einzelner Nachrichten.
- Alle Mitglieder brauchen Conversa 1.5 oder neuer: Einladungen aus 1.4.x werden nicht mehr angenommen, und
  Mitglieder mit 1.4.x erfahren nicht, wenn sie entfernt werden.

### 2.9 Abmelden
**Einstellungen → „Abmelden & lokale Daten löschen“** löscht alle lokalen Daten und den Keystore-Schlüssel.

### 2.10 Forward Secrecy
**Einstellungen → Privatsphäre & Empfang → „Forward Secrecy (nur ein Gerät)“.** Ist die Option bei beiden
Gesprächspartnern an, bekommt jede 1:1-Nachricht einen eigenen Schlüssel, der danach gelöscht wird: Wird später das
Passwort bekannt, bleiben ältere Nachrichten geschützt. Die Option gilt nur für ein Gerät pro Konto (weitere Geräte
können neue Nachrichten nicht lesen); Gruppen und die Kopien für eigene Geräte bleiben NIP-44. Beim Ausschalten und
beim Abmelden stellt die App Kontakte automatisch zurück.

### 2.11 Auf neue ID umziehen
**Einstellungen → Kontosicherheit.** Dort steht nach der Anmeldung, welche Schlüsselableitung das Konto nutzt.
Konten von vor 1.4 (V1) oder mit schwachem Passwort sollten umziehen: „Auf neue ID umziehen“, neues Passwort zweimal
eingeben. Die App erzeugt eine neue ID (gleicher Benutzername, neues Passwort, V2), schickt allen Kontakten eine
Umzugsmeldung und startet mit der neuen ID neu. Verlauf, Kontakte und Einstellungen bleiben, Nachrichten an die alte
ID kommen weiter an, und bestehende Gruppen laufen mit der alten ID weiter. Danach überall mit dem neuen Passwort
anmelden.

Bei den Kontakten erscheint im Chat „… ist auf eine neue ID umgezogen. Kontakt übernehmen?“. **Übernehmen** verschiebt
Chat und Namen zur neuen ID, **Ignorieren** blendet den Hinweis aus. Am besten den Umzug kurz auf anderem Weg
bestätigen lassen.

---

## 3. Architektur

```
┌────────────────────────── Android-App ──────────────────────────┐
│  UI (Jetpack Compose)                                           │
│   Login · 2FA · Chatliste · Chat · Anruf · Einstellungen        │
│                    │                                            │
│              MainViewModel  (Navigation, Login, 2FA)            │
│                    │                                            │
│               Messenger  (zentrale Logik)                       │
│   ┌───────────┬────────────┬──────────────┬──────────────┐      │
│   │ RelayPool │ ChatStore  │ MediaService │ CallManager  │      │
│   │ (Nostr)   │ (lokal)    │ (Blossom)    │ (WebRTC)     │      │
│   └─────┬─────┴─────┬──────┴──────┬───────┴──────┬───────┘      │
│         │      Vault/Keystore     │              │              │
└─────────┼─────────────────────────┼──────────────┼──────────────┘
          │ WSS (TLS)               │ HTTPS        │ DTLS-SRTP (P2P)
          ▼                         ▼              ▼
   Nostr-Relays (mehrere)    Blossom-Server   Gesprächspartner
   verschlüsselte Events     verschl. Blobs   (via STUN/TURN)
```

**Prinzip:** Alle Inhalte werden auf dem Gerät verschlüsselt, bevor sie es verlassen. Server
(Relays, Medien-Server, STUN/TURN) speichern bzw. leiten nur verschlüsselte Inhalte weiter und sind
austauschbar. Sie werden von unabhängigen Dritten betrieben, nicht von den Entwicklern der App. Technisch
bedingt sehen sie Verbindungs- und Metadaten wie IP-Adresse, Zeitpunkt, Datenmenge und den öffentlichen
Schlüssel des Empfängers.

---

## 4. Projektstruktur

```
app/src/main/java/io/github/eiji_der_sonnige/conversa/
├── ConversaApp.kt            Application (Benachrichtigungskanäle)
├── MainActivity.kt           Activity, FLAG_SECURE, Vordergrund-Status
├── MainViewModel.kt          Bildschirme, Login, 2FA, Einstellungen
├── crypto/
│   ├── Hex.kt                Hex, SHA-256, sicherer Zufall
│   ├── Bech32.kt             npub-Kodierung (BIP-173)
│   ├── Secp256k1.kt          BIP-340 Schnorr, ECDH (libsecp256k1)
│   ├── Nip44.kt              NIP-44 v2 Verschlüsselung
│   ├── DoubleRatchet.kt      X3DH und Double Ratchet (Forward Secrecy)
│   ├── Identity.kt           Argon2id-Schlüsselableitung, Passwortregeln, PreKeys
│   ├── AccountMove.kt        Signatur der Umzugsmeldung (Kontoumzug)
│   ├── Totp.kt               RFC 6238 TOTP, Base32
│   └── Vault.kt              Android Keystore (AES-256-GCM)
├── nostr/
│   ├── Event.kt              Nostr-Event, NIP-01-Serialisierung, Signatur
│   ├── RelayPool.kt          WebSocket-Verbindungen, Abos, Abfragen
│   └── GiftWrap.kt           NIP-17/NIP-59 (Rumor → Seal → Gift Wrap)
├── data/
│   ├── Models.kt             ChatMessage, Media, Contact
│   ├── ChatStore.kt          Kontakte & Nachrichten (verschlüsselt)
│   ├── MessageChunks.kt      Verlauf in Blöcken (nur Geändertes wird geschrieben)
│   ├── SecureFiles.kt        Verschlüsselte Dateien, sicheres Löschen
│   ├── RatchetStore.kt       PreKeys und Ratchet-States (Forward Secrecy)
│   ├── Inbox.kt              Puffer für Nachrichten bei gesperrtem Gerät
│   ├── AuthLimits.kt         Fehlversuche bei Anmeldung und 2FA (dauerhaft)
│   └── AppSettings.kt        Relays, Medien-Server, STUN, TURN, Tor
├── media/
│   ├── MediaService.kt       Verschlüsselung, Upload/Download (Blossom)
│   ├── ByteArrayMediaSource.kt  Abspielen aus dem Arbeitsspeicher
│   └── VoiceRecorder.kt      Sprachaufnahme in den Arbeitsspeicher (AAC/M4A, max. 5 min)
├── call/CallManager.kt       WebRTC-Anrufe, Signalisierung
├── core/
│   ├── Messenger.kt          Senden/Empfangen, Löschen, Lesebestätigungen, Kontosynchronisation
│   ├── GroupRules.kt         Signierte Gruppenzustände und Rechteprüfung
│   ├── GroupService.kt       Gruppen: Empfang, Prüfung, Verteilung (NIP-17-Fan-out)
│   ├── Session.kt            App-weit laufender Messenger (unabhängig von der Activity)
│   ├── ConnectionService.kt  Optionaler Hintergrunddienst, Herzschlag-Wecker, Neustart nach Boot/Update
│   ├── NetworkTime.kt        Uhrabweichung aus den Relay-Antworten
│   ├── AppLog.kt             Logausgaben nur in Debug-Builds
│   └── Notifier.kt           Benachrichtigungen ohne Inhalt (Nachrichten, Anrufe, Dienst)
└── ui/                       Compose-Bildschirme
    ├── Root.kt, LoginScreen.kt, TotpScreens.kt, ChatListScreen.kt,
    ├── ChatScreen.kt, VoiceUi.kt, CallScreen.kt, SettingsScreen.kt, Common.kt,
    ├── GroupInfoScreen.kt, QrScanner.kt, QrEncoder.kt, MoveAccountDialog.kt

app/src/test/java/io/github/eiji_der_sonnige/conversa/               Unit-Tests (Krypto, libsecp256k1, Double Ratchet, Gruppenrechte, Passwortprüfung, Verlaufsblöcke, Kontoumzug, Mediendaten, Dateinamen, QR, Relay-Wiederverbindung); DrProbe = Gegenstelle für Ende-zu-Ende-Tests
app/src/main/res/xml/network_security_config.xml       Nur TLS
app/src/main/res/xml/data_extraction_rules.xml         Keine Backups
app/src/main/res/values(-en)/strings.xml               Texte Deutsch (Standard) und Englisch
```

---

## 5. Identität & Anmeldung

Es gibt keine Registrierung auf einem Server. Die Identität ist ein **secp256k1-Schlüsselpaar**, das
deterministisch aus den Zugangsdaten berechnet wird:

```
V1 (Konten bis 1.3):
salt     = SHA-256("conversa-identity-v1:" + benutzername.trim().lowercase())
privKey  = Argon2id(passwort, salt, m = 64 MB, t = 3, p = 2, Länge = 32 Byte)
V2 (neue Konten ab 1.4):
salt     = SHA-256("conversa-identity-v2:" + benutzername.trim().lowercase())
privKey  = Argon2id(passwort, salt, m = 128 MB, t = 4, p = 2, Länge = 32 Byte)

pubKey   = x-Koordinate von privKey · G       (32 Byte, x-only, BIP-340)
Kontakt-ID = Bech32("npub", pubKey)
```

**Warum zwei Versionen?** Der öffentliche Schlüssel ist öffentlich. Wer den Benutzernamen kennt oder errät, kann
Passwörter offline durchprobieren. V2 macht jeden Versuch etwa 2,7-mal so teuer. Bestehende Konten bleiben bei V1,
sonst würde sich ihre Identität (Kontakt-ID, Verlauf) ändern. Da es keinen Server gibt, der die Version kennt,
prüft die Anmeldung zuerst V1 (Konto-Event vorhanden?) und dann V2. Gibt es keins von beiden, legt „Konto
erstellen“ ein V2-Konto an. Eine reine Anmeldung ohne gefundenes Konto nutzt wie bisher V1. Bei V2-Konten dauert
die Anmeldung dadurch etwas länger (zwei Ableitungen).

**Passwortregeln für neue Konten:** mindestens 12 Zeichen und 3 von 4 Zeichenklassen (ab 20 Zeichen genügen 2,
damit Passphrasen aus mehreren Wörtern möglich sind). Abgelehnt werden außerdem: der Benutzername im Passwort,
Tastatur- und Zahlenfolgen (1234, qwertz), Wiederholungen (aaaa) und ein gängiges Wort mit angehängten Ziffern oder
Zeichen (z. B. „Sommer2026!!“, auch in Leetspeak wie „P@ssw0rt“). Bestehende Passwörter sind davon nicht betroffen.

- Gleiche Zugangsdaten ergeben auf jedem Gerät dasselbe Konto.
- Ein Konto mit denselben Daten „neu zu erstellen“ ist gleichbedeutend mit Anmelden.
- Der Benutzername wird nirgends veröffentlicht.
- Nach dem Login wird der private Schlüssel mit dem Keystore verschlüsselt lokal gespeichert
  (`session.bin`, binär), damit nicht bei jedem Start neu abgeleitet werden muss. Passwort und Schlüssel werden
  nur in Zeichen- bzw. Byte-Puffern verarbeitet und danach überschrieben, nicht als (nicht löschbarer) String;
  beim Abmelden wird der Schlüssel im Speicher überschrieben. Android und die Tastatur halten Eingaben teils
  selbst; das lässt sich aus der App nicht verhindern.

### 5.1 Kontoumzug
Die ID lässt sich für ein bestehendes Konto nicht nachträglich härter machen, weil sie direkt aus den Zugangsdaten
entsteht. Echten Schutz bringt nur eine neue ID. Der Kontoumzug (Einstellungen → Kontosicherheit):
1. leitet aus gleichem Benutzernamen und **neuem** Passwort einen V2-Schlüssel ab (mit dem alten Passwort hätte ein
   Angreifer, der die alte ID geknackt hat, auch die neue);
2. zieht ein PreKey-Bundle der alten ID zurück und beendet ihre Ratchet-Sessions;
3. schickt allen angenommenen Kontakten eine Umzugsmeldung (Rumor Kind 25074, Tags `moved` = neue ID und `sig` =
   Schnorr-Signatur des neuen Schlüssels über `"conversa-move:" + alt + ":" + neu`), verpackt und signiert von der
   alten ID – zusammen belegen beide Signaturen, dass dieselbe Person beide Schlüssel besitzt;
4. veröffentlicht das Konto-Event der neuen ID mit den früheren privaten Schlüsseln (nur für die eigene ID lesbar)
   und vermerkt im Konto-Event der alten ID `movedTo`.

Danach empfängt die App an alle eigenen IDs, schreibt in jeder Gruppe mit der ID, mit der man dort Mitglied ist,
und hält die lokalen Daten am ursprünglichen Schlüssel. Kontakte übernehmen einen Umzug nur nach Bestätigung im Chat
– automatisch könnte sonst jemand mit dem geknackten alten Schlüssel Kontakte auf eine eigene ID umlenken. Ältere
Nachrichten der alten ID (bis zur Übernahme) landen im neuen Chat, spätere bleiben eine Nachrichtenanfrage.
Übernommene Umzüge stehen im Konto-Event und gelten auf allen Geräten.

---

## 6. Zwei-Faktor-Authentifizierung (2FA)

- **Verfahren:** TOTP nach RFC 6238 (HMAC-SHA1, 6 Ziffern, 30 s), Geheimnis 160 Bit, Base32.
- **Toleranz:** ±1 Zeitfenster (±30 s); zeitkonstanter Vergleich.
- **Netzwerkzeit:** Authenticator-Apps korrigieren ihre Uhr oft selbst. Damit eine falsch gehende
  Geräteuhr gültige Codes nicht ablehnt, ermittelt Conversa die Abweichung aus den `Date`-Headern der
  Relays (über TLS) und prüft den Code mit der korrigierten Zeit sowie zusätzlich mit der Geräteuhr.
  Bei einem falschen Code zeigt die App die erkannte Abweichung an.
- **Brute-Force-Schutz:** Nach 5 Fehlversuchen Sperre von 30 s, danach exponentiell steigend.
- **Speicherung:** Das Geheimnis liegt verschlüsselt (NIP-44, nur für dich lesbar) im Konto-Event auf den
  Relays und zusätzlich verschlüsselt im lokalen Speicher. Dadurch gilt 2FA auch auf neuen Geräten.
- **Abfrage:** beim Login (vor dem Speichern der Sitzung) und bei jedem App-Kaltstart.
- **Deaktivieren:** nur mit gültigem aktuellem Code.

- **Ohne Relay-Antwort kein Login:** Antwortet beim Anmelden kein Relay, bricht Conversa ab (seit 1.2.2).
  Vorher ließ sich die 2FA auf einem neuen Gerät durch einen Login im Flugmodus überspringen, und
  „Konto erstellen“ konnte ein bestehendes Konto (Kontakte, 2FA) mit einem leeren überschreiben.

> **Wichtig – Grenzen der 2FA:** Da es keinen Server gibt, wird die 2FA nur in der App selbst
> durchgesetzt. Sie ist eine **zusätzliche Sperre der App** (z. B. bei einem fremden oder geteilten
> Gerät). Sie schützt **nicht** vor jemandem, der Benutzername und Passwort kennt: Der private
> Schlüssel ergibt sich allein aus diesen beiden Angaben und kann mit jeder Nostr-Software benutzt
> werden. Das 2FA-Geheimnis selbst ist mit demselben Schlüssel verschlüsselt. Der eigentliche Schutz
> ist daher ein **langes, einzigartiges Passwort**.

---

## 7. Kryptografie

| Zweck | Verfahren | Datei |
|---|---|---|
| Schlüsselableitung | Argon2id (neue Konten: 128 MB, 4 Iterationen; bis 1.3: 64 MB, 3 Iterationen) | `crypto/Identity.kt` |
| Signaturen | Schnorr / BIP-340 auf secp256k1, libsecp256k1 (konstantzeitig) | `crypto/Secp256k1.kt` |
| Schlüsselaustausch | ECDH secp256k1 (x-Koordinate), libsecp256k1 (konstantzeitig) | `crypto/Secp256k1.kt` |
| Nachrichten | NIP-44 v2: HKDF-SHA256, ChaCha20, HMAC-SHA256, Padding | `crypto/Nip44.kt` |
| Forward Secrecy (optional) | X3DH + Double Ratchet auf secp256k1, HKDF-SHA256, ChaCha20, HMAC-SHA256 | `crypto/DoubleRatchet.kt` |
| Metadatenschutz | Gift Wrap NIP-59 / Private DMs NIP-17 | `nostr/GiftWrap.kt` |
| Medien | AES-256-GCM, zufälliger Schlüssel & Nonce pro Datei, SHA-256-Prüfung | `media/MediaService.kt` |
| Anrufe | WebRTC DTLS-SRTP | `call/CallManager.kt` |
| Lokale Daten | AES-256-GCM, Schlüssel im Android Keystore (TEE) | `crypto/Vault.kt` |
| 2FA | TOTP RFC 6238 (HMAC-SHA1) | `crypto/Totp.kt` |

### 7.1 NIP-44 v2 im Detail
```
conversation_key = HMAC-SHA256(key = "nip44-v2", ECDH_x(meinPriv, seinPub))
nonce            = 32 zufällige Bytes
(chacha_key, chacha_nonce, hmac_key) = HKDF-Expand(conversation_key, info = nonce, 76 Byte)
padded           = Länge (2 Byte, big-endian) || Klartext || Nullen bis zur Padding-Größe
ciphertext       = ChaCha20(chacha_key, chacha_nonce, padded)
mac              = HMAC-SHA256(hmac_key, nonce || ciphertext)
payload          = Base64(0x02 || nonce || ciphertext || mac)
```
Beim Entschlüsseln wird zuerst der MAC zeitkonstant geprüft; manipulierte Nachrichten werden verworfen.

### 7.2 Gift Wrap (dreistufig)
1. **Rumor** (Kind 14/15/25050): echter Inhalt, `pubkey` = Absender, **unsigniert** (abstreitbar).
2. **Seal** (Kind 13): Rumor mit NIP-44 verschlüsselt, vom Absender signiert, Zeitstempel zufällig bis 2 Tage zurück.
3. **Gift Wrap** (Kind 1059): Seal mit NIP-44 an den Empfänger verschlüsselt, signiert mit einem
   **Einmal-Schlüssel**, Tag `["p", Empfänger]`.

Beim Entpacken wird geprüft: Seal-Signatur gültig, Rumor-ID korrekt und Rumor-Autor = Seal-Signierer
(Schutz vor Identitätsfälschung).

### 7.3 Verifikation
Die Implementierungen werden in `CryptoTest.kt` gegen offizielle Testvektoren geprüft:
BIP-340 (Vektor 0), NIP-44 (Konversationsschlüssel und Verschlüsselung), RFC 6238, Bech32-Roundtrip,
Gift-Wrap-Roundtrip inklusive „Dritte können nicht entschlüsseln“ und Double Ratchet (Reihenfolge, Manipulation,
Wiederholung). `Secp256k1NativeTest.kt` vergleicht libsecp256k1 mit der früheren Bouncy-Castle-Fassung
(Schlüssel, Signaturen und ECDH bitgenau gleich) und prüft ungültige Eingaben.

---

## 8. Netzwerk & Protokoll

### 8.1 Warum Nostr statt Blockchain?
Auf einer Blockchain wären Daten dauerhaft öffentlich, Transaktionen kosten Gebühren und sind langsam,
und die Kommunikationsbeziehungen wären sichtbar. Nostr ist in der Regel kostenlos nutzbar, dezentral
(viele unabhängige Relays), schwer zu zensieren und unterstützt verschlüsselte private Nachrichten,
bei denen Absender und Inhalt gegenüber den Relays verborgen sind.

### 8.2 Standard-Relays
```
wss://relay.damus.io
wss://nos.lol
wss://relay.primal.net
wss://nostr.mom
wss://relay.snort.social
```
> **Hinweis:** Diese Relays sind lediglich austauschbare Standard-Voreinstellungen. Sie werden von
> unabhängigen Dritten betrieben. Die Entwickler von Conversa betreiben sie nicht und haben keinen Einfluss auf
> ihre Verfügbarkeit, Speicherdauer, Inhalte oder Datenverarbeitung. Die Liste kann in den Einstellungen
> beliebig geändert werden, z. B. auf selbst betriebene Relays.
Die App verbindet sich mit allen gleichzeitig. Bei Verbindungsabbruch wird automatisch neu verbunden:
im Vordergrund nach 1, 2, 4, 8 s, danach alle 10 s; im Hintergrund höchstens alle 60 s (Akku). Beim Öffnen
der App werden fehlende Relays sofort neu verbunden. Events werden an alle verbundenen Relays gesendet und gepuffert,
falls gerade keines erreichbar ist.

### 8.3 Verwendete Event-Arten
| Kind | Bedeutung | Sichtbar für Relays |
|---|---|---|
| 1059 | Gift Wrap (Hülle für alles Private) | nur Empfänger-Schlüssel |
| 13 | Seal (innerhalb des Gift Wrap) | nein |
| 14 | Textnachricht (Rumor) | nein |
| 15 | Datei/Bild/Video/Sprachnachricht (Rumor; Sprachnachrichten mit zusätzlichem Tag `duration` in ms) | nein |
| 5 | Löschung (Rumor, Tags `["e", <Nachrichten-ID>]`), an sich selbst und bei „für alle“ an den Partner | nein |
| 25051 | Lesebestätigung (Rumor, Tags `["e", <ID>]`), nur an den Partner, Gift Wrap läuft nach 30 Tagen ab | nein |
| 25050 | Anruf-Signalisierung (Rumor), Gift Wrap läuft nach 120 s ab | nein |
| 30078 | Konto-Daten (Kontakte, blockierte Absender, bestätigte Gruppen, übernommene Umzüge, 2FA, nach einem Kontoumzug die früheren Schlüssel), NIP-44 an sich selbst | nur Autor; d-Tag ist ein undurchsichtiger Hash |
| 30078 | PreKey-Bundle (nur mit Forward Secrecy): öffentliche Einmal-Schlüssel, signierter PreKey | ja (zeigt, dass die Option genutzt wird); d-Tag aus dem Schlüssel abgeleitet |
| 25052 | Forward-Secrecy-Steuernachricht („off“, „reset“), nur per Double Ratchet gültig | nein |
| 25073 | „Aus der Gruppe entfernt“ (nur Folgenummer, keine Mitgliederliste), an Entfernte | nein |
| 25074 | Kontoumzug (Tags `moved`, `sig`), an alle angenommenen Kontakte | nein |
| 14/15 mit Tag `g` | Gruppennachricht (Rumor mit `p`-Tag je Mitglied und Gruppen-ID), einzeln an jedes Mitglied verpackt | nein |
| 25070 | Gruppenzustand (Rumor mit signiertem Zustand + Gründung), an die verbleibenden und neuen Mitglieder; neue erhalten zusätzlich die Kette ab dem letzten vom Gründer signierten Zustand | nein |
| 25071 | Signierter Gruppenzustand (im Rumor 25070): Name, Ersteller, Admins, Mitglieder, Folgenummer, Vorgänger | nein |
| 25072 | „Gruppe verlassen/lokal gelöscht“, nur an die eigenen Geräte | nein |
| 24242 | Blossom-Upload-Autorisierung (Einmal-Schlüssel) | nur Medien-Server |

### 8.4 Abonnement
```json
["REQ", "inbox", {"kinds":[1059], "#p":["<eigener pubkey>", "<frühere pubkeys nach Kontoumzug>"], "since": <letzte Sync − 3 Tage>}]
```
Beim ersten Login ohne `since`, dafür mit `limit: 2000`, um den Verlauf wiederherzustellen. Der Filter
wird jede Minute fortgeschrieben, damit eine Neuverbindung nicht erneut den ganzen Verlauf anfordert.
Jedes empfangene Event wird auf gültige ID und Signatur geprüft; ungültige werden verworfen.

**Verbindungsprüfung (Herzschlag):** Statt eigener WebSocket-Pings je Relay sendet Conversa an alle Relays
gleichzeitig eine Abfrage ohne Treffer (`["REQ","hb",{"ids":["000…"],"limit":1}]`), die jedes Relay mit
`EOSE` beantwortet. Kommt bis zum nächsten Herzschlag keine Antwort, wird das Relay neu verbunden. Takt:
30 s im Vordergrund, 4 min im Hintergrund (zusätzlich ein Android-Wecker alle 5 min, weil Timer im
Tiefschlaf stehen bleiben). Gebündelte Herzschläge lassen das Funkmodul zwischendurch schlafen. Nach einem
Netzwechsel (z. B. WLAN → Mobilfunk) wird sofort neu verbunden.

---

## 9. Nachrichtenfluss

**Senden**
1. Rumor erzeugen, lokal mit Status `SENDING` speichern.
2. Zwei Gift Wraps erzeugen: einen für den Empfänger, einen für sich selbst (für Multi-Device-Verlauf).
3. An alle Relays senden.
4. Bestätigt ein Relay (`OK`), wird der Status `SENT` (✓). Nach 20 s ohne Bestätigung: `FAILED`. Kommt die
   Bestätigung später doch noch (gepufferte Events werden nach einer Neuverbindung erneut gesendet), wird
   aus `FAILED` wieder `SENT`. „Erneut senden“ verschickt dieselben Events, damit keine Duplikate entstehen.
5. Liest der Partner die Nachricht, schickt seine App eine Lesebestätigung: Status `READ` (✓✓). Status
   werden nur „hochgestuft“; eine erneut synchronisierte Kopie setzt ✓✓ nicht auf ✓ zurück.

**Empfangen**
1. Gift Wrap entpacken und prüfen.
2. Unbekannter Absender: Nur Text- und Dateinachrichten legen einen Kontakt als „Nachrichtenanfrage“
   (`accepted = false`) an. Anrufsignale, Lesebestätigungen und Löschungen von Unbekannten werden verworfen.
3. Nachricht speichern (Duplikate werden über die Rumor-ID erkannt, gelöschte IDs ignoriert).
4. Ist der Chat offen und die App sichtbar: als gelesen markieren und (falls eingeschaltet) Lesebestätigung
   senden. Sonst: Benachrichtigung ohne Inhalt und Absender.

**Löschen**
- „Für mich“: Die Nachricht wird lokal entfernt, ihre ID dauerhaft als gelöscht gemerkt (sonst käme sie bei
  der nächsten Synchronisierung zurück) und eine Löschung (Kind 5) verschlüsselt an sich selbst gesendet –
  so gilt sie auch auf anderen Geräten und nach einer Neuanmeldung. Zwischengespeicherte Medien werden entfernt.
- „Für alle“: zusätzlich geht die Löschung an den Partner. Dessen App entfernt nur Nachrichten, die der
  Absender der Löschung selbst geschrieben hat – niemand kann fremde Nachrichten beim anderen löschen.

**Lesebestätigungen** werden nur an angenommene Kontakte gesendet, nie an Nachrichtenanfragen, und nur
für Nachrichten der letzten 30 Tage. Wer sie abschaltet, sieht auch die der anderen nicht.

### 9.1 Gruppenchats (Aufbau und Sicherheit)

**Verschlüsselung.** Wie in NIP-17 vorgesehen wird jede Gruppennachricht einzeln für jedes aktuelle Mitglied
als Gift Wrap verpackt (plus eine Kopie für die eigenen Geräte). Es gibt **keinen gemeinsamen Gruppenschlüssel**.
Wer entfernt wird, erhält ab diesem Moment schlicht keine neuen Nachrichten mehr. Der Effekt entspricht einer
„Schlüsselerneuerung“, ohne dass ein alter Schlüssel weiterhin nutzbar wäre. Relays sehen wie bei 1:1-Chats nur
einzelne Empfänger-Schlüssel, aber keine Gruppe und keine Mitgliederliste. Ein gemeinsamer Gruppenschlüssel wurde
bewusst verworfen: Dafür müssten alle Mitglieder dieselbe Gruppenadresse abonnieren, und Relays könnten daran die
Mitgliederliste erkennen.

**Signierte Admin-Rechte.** Jeder Gruppenzustand (Name, Ersteller, Admins, Mitglieder, gelöscht ja/nein) ist ein
von der handelnden Person signiertes Nostr-Event (Kind 25071) mit fortlaufender Nummer und Verweis auf den
Vorgänger. Die **Gruppen-ID ist die Event-ID der Gründung**, die nur der Ersteller signieren kann. Jedes Gerät
prüft jede Änderung selbst (`core/GroupRules.kt`, mit Unit-Tests):
- nur Admins laden ein, entfernen, ernennen Admins (höchstens 5), benennen um und löschen;
- nur der Ersteller setzt andere Admins ab oder entfernt sie; der Ersteller bleibt immer Mitglied und Admin;
- jedes Mitglied darf sich selbst entfernen (verlassen), sonst nichts;
- höchstens 32 Mitglieder; nach dem Löschen sind keine Änderungen mehr möglich.
Gleichzeitige Änderungen zweier Admins werden auf allen Geräten gleich aufgelöst (der Zustand mit der kleineren ID gilt).

**Grenzen (ehrlich):**
- Neue Mitglieder treten nur bei, wenn die mitgeschickte Kette ab einem vom Gründer signierten Zustand jeden Schritt
  nach den Regeln bestätigt (seit 1.5). Ein **ehemaliger Admin** kann aber ab der Zeit, in der er Admin war,
  weiterhin eine gültig signierte, abweichende Fassung vorspielen; ohne zentrale Instanz oder MLS lässt sich das
  nicht verhindern. In Gruppen von vor 1.5 kann zunächst nur der Gründer einladen, bis er die Gruppe einmal ändert.
- Den Zeitpunkt einer Nachricht legt der Absender fest. Zukunftsdaten werden auf höchstens 10 Minuten begrenzt, und
  Nachrichten ehemaliger Mitglieder werden nur bis 2 Tage nach dem Austritt angenommen.
- Wer entfernt wird, erhält nur die Meldung „entfernt“, nicht die verbleibende Mitgliederliste.
- Löschen (Gruppe für alle löschen) wirkt nur auf Geräten mit Conversa, die die Löschung empfangen. Kopien,
  Screenshots und verschlüsselte Daten auf Relays lassen sich nicht garantiert entfernen.
- Neue Mitglieder können frühere Nachrichten nicht lesen (sie wurden nicht für sie verschlüsselt).

---

## 10. Bilder, Videos & Sprachnachrichten

1. Auswahl über die Android-Fotoauswahl (max. 50 MB).
2. Verschlüsselung mit einem zufälligen AES-256-GCM-Schlüssel und einer 12-Byte-Nonce.
3. Upload des verschlüsselten Blobs per `PUT /upload` an einen Blossom-Server
   (Standard-Voreinstellung: `nostr.download`, `blossom.yakihonne.com`, `files.sovbit.host` – Server, die verschlüsselte Dateien annehmen; von Dritten betrieben, in den
   Einstellungen austauschbar). Die Autorisierung wird mit einem **Einmal-Schlüssel** signiert, sodass der
   Server den Upload nicht dem Nostr-Konto zuordnen kann. IP-Adresse, Zeitpunkt und Dateigröße sind für
   den Server dennoch sichtbar.
4. Versand als Rumor Kind 15 mit den Tags `file-type`, `encryption-algorithm`, `decryption-key`,
   `decryption-nonce`, `x` (SHA-256 des Blobs) und `size`.
5. Beim Empfang: Download (Fallback über alle konfigurierten Server per SHA-256), Integritätsprüfung,
   Entschlüsselung. Bilder, Videos und Sprachnachrichten werden nur im Arbeitsspeicher entschlüsselt und von dort
   abgespielt (`MediaDataSource`), nie als unverschlüsselte Datei abgelegt.

**Sprachnachrichten** werden mit dem Mikrofon als AAC (Mono, 44,1 kHz, 48 kbit/s, ca. 360 KB pro Minute) in eine
anonyme Datei im Arbeitsspeicher (`memfd`) aufgenommen, genau wie Bilder verschlüsselt und hochgeladen.
Sie haben den MIME-Typ `audio/mp4` und zusätzlich das Tag `duration` (Länge in ms), damit die Länge schon vor
dem Laden angezeigt wird. Abgespielt wird immer nur eine Sprachnachricht gleichzeitig. Bei Nachrichtenanfragen
wird – wie bei Bildern – erst nach Tippen geladen.

---

## 11. Sprach- & Videoanrufe

- **Transport:** WebRTC, direkt Peer-to-Peer, verschlüsselt mit DTLS-SRTP.
- **NAT-Durchdringung:** STUN-Server von Google (`stun.l.google.com`) und Cloudflare
  (`stun.cloudflare.com`) als Voreinstellung, optional eigener TURN-Server. Diese Betreiber erhalten dabei
  die IP-Adresse; die Entwickler von Conversa betreiben diese Server nicht.
- **IP-Adresse:** Bei direkten P2P-Anrufen sieht der Gesprächspartner die IP-Adresse. Abhilfe: eigener
  TURN-Server mit der Option „Nur über TURN“ (dann sieht der TURN-Betreiber die IP-Adresse).
- **Signalisierung:** JSON-Nachrichten in Gift Wraps (Kind 25050), die nur 60 s lang angenommen werden:

| Typ | Inhalt |
|---|---|
| `offer` | SDP-Angebot, `video: true/false`, `callId` |
| `answer` | SDP-Antwort |
| `candidates` | gebündelte ICE-Kandidaten (alle 600 ms) |
| `hangup` / `reject` / `busy` | Beenden, Ablehnen, besetzt |

Weil die Signalisierung Ende-zu-Ende-verschlüsselt und signiert ist, sind die DTLS-Fingerprints
authentifiziert. Das schützt gegen Man-in-the-Middle-Angriffe durch Relays oder das Netzwerk, solange
die Schlüssel der beiden Teilnehmer nicht kompromittiert sind. Anrufe von nicht angenommenen
Kontakten werden ignoriert.

---

## 12. Datenspeicherung

| Ort | Inhalt | Schutz |
|---|---|---|
| Nostr-Relays | Gift Wraps (Nachrichten), Konto-Event | NIP-44 / Gift Wrap |
| Blossom-Server | Mediendateien | AES-256-GCM |
| `files/secure/session.bin` | privater Schlüssel, Benutzername, Schlüsselableitung, frühere Schlüssel nach Kontoumzug (binär) | Keystore AES-256-GCM (geschützt) |
| `files/secure/chats_<id>.json` | Kontakte, lokale Anzeigenamen, blockierte Absender, übernommene Umzüge, Gruppen (signierte Zustände), IDs gelöschter Nachrichten und Gruppen, 2FA-Cache, Sync-Zeitpunkt, Verzeichnis der Nachrichtenblöcke | Keystore AES-256-GCM (geschützt) |
| `files/secure/msg_<id>_<hash>` | Nachrichten eines Chats in Blöcken von im Mittel 256 (höchstens 1024); Dateiname aus geheimem Salz, verrät keinen Kontakt | Keystore AES-256-GCM (geschützt) |
| `files/secure/settings.json`, `limits.json` | Netzwerkeinstellungen, Fehlversuche bei Anmeldung und 2FA | Keystore AES-256-GCM (Empfang) |
| `files/secure/prekeys.json`, `dr_<kontakt>` | nur mit Forward Secrecy: eigene PreKeys, Ratchet-State je Kontakt | Keystore AES-256-GCM (Empfang) |
| `files/secure/inbox.json`, `inbox_dr.json` | bei gesperrtem Gerät empfangene Nachrichten, bis zum Entsperren | Keystore AES-256-GCM (Empfang) |
| `cache/media_enc/` | heruntergeladene Medien (verschlüsselt) | AES-256-GCM |

„Geschützt“ heißt: nur bei entsperrtem Gerät nutzbar; „Empfang“: auch bei gesperrtem Gerät, damit Nachrichten im
Hintergrund ankommen. Dateien werden atomar geschrieben (`AtomicFile`). Vom Verlauf werden nur geänderte Blöcke neu
geschrieben. Beim Abmelden werden alle Verzeichnisse und die Keystore-Schlüssel gelöscht.

---

## 13. Sicherheitsmaßnahmen

Die folgenden Maßnahmen reduzieren Risiken, schließen sie aber nicht vollständig aus
(siehe [Abschnitt 17](#17-bekannte-einschränkungen)).

- Ende-zu-Ende-Verschlüsselung aller Inhalte; Server sehen nur Chiffretext.
- Reduzierte Metadaten: Absender und Inhalt sind für Relays verborgen, der Zeitpunkt wird verschleiert,
  die Nachrichtenlänge nur grob erkennbar (Padding). Sichtbar bleiben u. a. IP-Adresse,
  Verbindungszeitpunkte und der öffentliche Schlüssel des Empfängers.
- Prüfung jeder Signatur und Event-ID; Schutz vor Identitätsfälschung beim Entpacken.
- Lokale Verschlüsselung mit hardwaregestütztem Keystore-Schlüssel.
- `FLAG_SECURE`: keine Screenshots, Bildschirmaufnahmen oder Vorschau im App-Umschalter.
- Keine Backups (`allowBackup=false`, Datenextraktionsregeln schließen alles aus).
- Nur TLS-Verbindungen, nur System-Zertifikate (`network_security_config.xml`).
- Benachrichtigungen ohne Inhalt und Absender (`VISIBILITY_PRIVATE`).
- Starke Passwortregeln, speicherharte Schlüsselableitung (Argon2id); Kontoumzug für ältere Konten.
- Signaturen und Schlüsselaustausch mit libsecp256k1 (konstantzeitig, keine Timing-Seitenkanäle).
- Passwort und private Schlüssel nur in überschreibbaren Puffern, Medien nur im Arbeitsspeicher entschlüsselt.
- Optional Forward Secrecy für 1:1-Chats (Double Ratchet).
- Sperre nach Fehlversuchen bei Anmeldung (5 → 5 Minuten) und 2FA-Codes, auch nach einem Neustart der App.
- Keine Logausgaben in Release-Builds.
- Spam-/Belästigungsschutz durch Nachrichtenanfragen mit Obergrenzen, Blockieren und begrenzte Gruppeneinladungen.
- Gruppenrechte werden kryptografisch (Signaturen) auf jedem Gerät geprüft, nicht nur in der Oberfläche.
- Empfangene Dateinamen werden bereinigt (keine Pfade, keine versteckten Richtungszeichen); Dateien werden nie
  automatisch geöffnet.
- Warnung vor Anrufen mit Tor ohne TURN-Server (Anrufe laufen nicht über Tor).
- Kopierte Nachrichten und das 2FA-Geheimnis werden in der Zwischenablage als vertraulich markiert.
- Optional: Tor (Orbot) für alle Verbindungen, TURN-only-Anrufe zum Verbergen der IP-Adresse.
- Keine Werbung, kein Tracking, keine Analyse, keine Google-Dienste.

---

## 14. Einstellungen

| Bereich | Option |
|---|---|
| Deine Kontakt-ID | npub als QR-Code und Text, kopieren |
| Kontosicherheit | genutzte Schlüsselableitung; auf neue ID umziehen |
| 2FA | aktivieren / deaktivieren |
| Privatsphäre & Empfang | Lesebestätigungen senden (Standard: an); im Hintergrund verbunden bleiben (Standard: aus, mit Akku-Hinweis); Akku-Optimierung ausschalten; Medien automatisch laden; Forward Secrecy (Standard: aus); blockierte Absender verwalten |
| Netzwerk | Relay-Liste (`wss://`), Medien-Server (`https://`), Tor über Orbot (SOCKS `127.0.0.1:9050`) |
| Anrufe | STUN-Server (leer = kein STUN); TURN-URL, -Benutzer, -Passwort; „Nur über TURN“ |
| Info | Version, Build, Gerät, Android-Version, Installations-/Update-Datum, Paketname, Relay-Status, Verschlüsselungsverfahren, Open-Source-Lizenzen |
| Abmelden | löscht alle lokalen Daten |

Nach dem Speichern der Netzwerkeinstellungen wird die Verbindung mit den neuen Werten neu aufgebaut.
Lesebestätigungen und Hintergrundempfang gelten sofort, ohne Neuverbindung.

---

## 15. Berechtigungen

| Berechtigung | Zweck |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Relays, Medien-Server, Anrufe |
| `CAMERA` | Videoanrufe und QR-Scanner (wird erst bei Bedarf angefragt; das Scan-Bild wird nur lokal ausgewertet) |
| `RECORD_AUDIO` | Anrufe und Sprachnachrichten (wird erst bei Bedarf angefragt) |
| `MODIFY_AUDIO_SETTINGS` | Lautsprecher/Hörer umschalten |
| `POST_NOTIFICATIONS` | Hinweis auf neue Nachrichten und eingehende Anrufe |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | optionaler Hintergrundempfang (Typ „specialUse“: dauerhafte Relay-Verbindung ohne Google-Push) |
| `RECEIVE_BOOT_COMPLETED` | Hintergrundempfang nach Neustart des Handys wieder aufnehmen (nur wenn eingeschaltet) |
| `WAKE_LOCK` | CPU wenige Sekunden wach halten, um eine eingetroffene Nachricht im Standby zu verarbeiten |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | auf Wunsch: Systemdialog „Akku-Optimierung ausschalten“ öffnen |
| `USE_FULL_SCREEN_INTENT` | eingehenden Anruf bei ausgeschaltetem Bildschirm anzeigen |

Für die Auswahl von Medien und Dateien und das Speichern empfangener Dateien ist keine Speicherberechtigung nötig
(Android-Foto- und Dateiauswahl).

---

## 16. Build, Tests & Entwicklung

**Voraussetzungen:** Android Studio (mit JBR/Java 17+), Android SDK 37, Gradle 9.6 (Wrapper), AGP 9.5.3, Kotlin 2.2.

```powershell
# Java aus Android Studio verwenden
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"

# Unit-Tests (Kryptografie)
.\gradlew.bat :app:testDebugUnitTest

# Debug-APK  ->  app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat :app:assembleDebug

# Release-APKs (vor Veröffentlichung signieren!)
.\gradlew.bat :app:assembleRelease
```
Das Release erzeugt eine APK pro Prozessortyp (`app-arm64-v8a-release.apk`, `app-armeabi-v7a-release.apk`,
`app-x86_64-release.apk`) und eine `app-universal-release.apk`. R8 entfernt dabei nur ungenutzten
Bibliothekscode (keine Optimierung, keine Umbenennung, siehe `app/proguard-rules.pro`).

**Release signieren:**
1. Einmalig einen Signaturschlüssel erzeugen (außerhalb des Projektordners speichern, z. B.
   `C:\Users\<Name>\Keystores\conversa-release.jks`):
   ```powershell
   New-Item -ItemType Directory -Force "$env:USERPROFILE\Keystores"
   & "C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe" -genkeypair -v `
     -keystore "$env:USERPROFILE\Keystores\conversa-release.jks" `
     -alias conversa -keyalg RSA -keysize 4096 -validity 10000
   ```
2. `keystore.properties.example` nach `keystore.properties` kopieren und ausfüllen
   (Pfade mit `/` schreiben). Diese Datei ist in `.gitignore` und wird nie hochgeladen.
3. `.\gradlew.bat :app:assembleRelease` → `app\build\outputs\apk\release\app-<abi>-release.apk`
4. Schlüsseldatei und Passwörter sicher sichern (z. B. Passwort-Manager + USB-Stick). Ohne diesen
   Schlüssel können keine Updates mehr veröffentlicht werden, die sich über die alte Version
   installieren lassen.

**Paketname:** `io.github.eiji_der_sonnige.conversa` (Bindestriche sind in Paketnamen nicht erlaubt).

**Version erhöhen:** `app/build.gradle.kts` → `versionCode` und `versionName`.
**App-Symbol:** adaptive Icons in `res/mipmap-*/ic_launcher_foreground.png` und
`ic_launcher_monochrome.png`, Hintergrundfarbe in `res/values/ic_launcher_background.xml`.

**Testen mit zwei Geräten:** App auf zwei Geräten/Emulatoren installieren, je ein Konto erstellen,
Kontakt-IDs austauschen, Nachrichten, Medien und Anrufe ausprobieren.

**Gegenstelle für Ende-zu-Ende-Tests (`DrProbe`):** Ein Unit-Test, der über echte Relays als zweiter Teilnehmer
mit einer App-Instanz spricht (Forward Secrecy, Gruppen, Kontoumzug). Aufruf z. B.
`.\gradlew.bat :app:testDebugUnitTest --tests "*DrProbe*" "-Pdr.probe=send" "-Pdr.peer=<npub>" --rerun-tasks`;
die Phasen stehen im Kopf von `DrProbe.kt`, die Ausgabe im Test-XML.

---

## 17. Bekannte Einschränkungen

> **Nutzung auf eigenes Risiko.** Conversa ist auf Anonymität und Ende-zu-Ende-Verschlüsselung
> ausgelegt, gibt aber keine Garantie für vollständige Anonymität oder Sicherheit.

- **Metadaten bei Dritt-Servern:** Relays, Blossom- und STUN-Server erhalten technisch bedingt die
  IP-Adresse (ohne Tor) sowie Zeitpunkte, Datenmengen und den öffentlichen Schlüssel des Empfängers.
- **Passwort-Wiederherstellung** ist prinzipbedingt unmöglich.
- **2FA** wird nur in der App durchgesetzt und schützt nicht vor jemandem, der Benutzername und
  Passwort kennt (siehe Abschnitt 6).
- **Offline-Rateangriffe:** Der öffentliche Schlüssel ist auf den Relays sichtbar. Wer den Benutzernamen
  errät, kann Passwörter offline durchprobieren; Argon2id (neue Konten: 128 MB, 4 Durchläufe; ältere: 64 MB)
  bremst das nur, und die Passwortprüfung lehnt typische Muster ab. Wiederverwendete Passwörter sind
  trotzdem ein reales Risiko. Ältere Konten können auf eine neue ID umziehen (Abschnitt 5.1); Nachrichten, die
  vorher an die alte ID gingen, bleiben so angreifbar wie die alte ID.
- **Bilder von bekannten Kontakten** werden automatisch von der Adresse geladen, die der Absender
  angibt; dieser Server sieht dabei die IP-Adresse (ohne Tor). Bei Nachrichtenanfragen erst nach Tippen.
- **Tor und Anrufe:** Anrufe laufen nicht über Tor. Mit Tor und eingetragenem TURN-Server wird
  „Nur über TURN“ automatisch erzwungen; ohne TURN-Server sieht der Gesprächspartner die IP-Adresse
  (die App warnt vor dem Anruf).
- **Forward Secrecy nur optional:** Standard ist NIP-44 mit statischen Schlüsseln. Wird das Passwort
  kompromittiert, sind auf Relays gespeicherte alte Nachrichten lesbar – außer in 1:1-Chats, in denen beide die
  Option eingeschaltet hatten. Die Option gilt nur für ein Gerät pro Konto; Gruppen und eigene Kopien bleiben
  NIP-44. Ratchet-States sind auch bei gesperrtem Gerät nutzbar (Hintergrundempfang). (Anrufe haben Forward Secrecy.)
- **Empfang im Hintergrund nur mit eingeschaltetem Hintergrunddienst:** Es gibt keine Push-Benachrichtigungen
  über Google (bewusst). Ist die Option aus, kommen Nachrichten und Anrufe nur an, solange die App läuft. Ist
  sie an, kostet das Akku (Schätzung 1–5 % pro Tag). Manche Hersteller beenden den Dienst trotzdem.
- **„Für alle löschen“ und Lesebestätigungen** funktionieren nur, wenn der Partner Conversa ab 1.3 nutzt
  (andere Nostr-Apps ignorieren sie). Löschen kann nicht verhindern, dass der Partner eine Nachricht schon
  gesehen, kopiert oder fotografiert hat. Die verschlüsselten Kopien bleiben auf Relays und Medien-Servern
  liegen, bis diese sie entfernen; lesbar sind sie ohne Schlüssel nicht.
- **Lesebestätigungen verraten**, wann du eine Nachricht gelesen hast (abschaltbar).
- **IP-Adresse bei Anrufen:** Ohne TURN-Server sieht der Gesprächspartner die IP-Adresse.
- **Datenhaltung:** Öffentliche Relays und Medien-Server können alte Daten löschen oder Größenlimits haben.
- **Gruppen:** siehe Grenzen in Abschnitt 9.1. Höchstens 32 Mitglieder (jede Nachricht wird einzeln für
  jedes Mitglied verschlüsselt, das kostet bei großen Gruppen Rechenzeit und Datenvolumen).
- **Kontoumzug:** Kontakte mit App 1.4.x kennen die Umzugsmeldung nicht und sehen die neue ID als
  Nachrichtenanfrage. In bestehenden Gruppen bleibt man mit der alten ID Mitglied.
- **Kein unabhängiges Sicherheits-Audit.** Signaturen und Schlüsselaustausch nutzen libsecp256k1; Argon2, HKDF und
  ChaCha20 kommen aus Bouncy Castle.
- **APK-Größe** ca. 24 MB (arm64), 19 MB (armeabi-v7a), 25 MB (x86_64), 46 MB (universal).
- Getestet mit Unit-Tests und im Emulator (Android 17, Release-Build) gegen die Gegenstelle `DrProbe`. Frühere
  Versionen hat der Projektinhaber zusätzlich auf echten Geräten getestet; **1.5.0 ist auf echten Handys noch nicht
  getestet.** Probleme bitte als Issue melden: https://github.com/Eiji-der-Sonnige/Conversa/issues. Sprachnachrichten wurden im Emulator nur mit stummer
  Aufnahme geprüft.

---

## 18. Mögliche Erweiterungen

- UnifiedPush als akkusparendere Alternative zum Hintergrunddienst
- Forward Secrecy für mehrere Geräte und für Gruppen (z. B. MLS)
- Biometrische App-Sperre
- Sicherheitsnummern-Vergleich zur Kontaktverifizierung
- Eigener Relay- und Blossom-Server für volle Kontrolle

---

## 19. Abhängigkeiten & Lizenzen

| Bibliothek | Version | Lizenz |
|---|---|---|
| Jetpack Compose (BOM) | 2026.02.01 | Apache 2.0 |
| AndroidX Core / Activity / Lifecycle | 1.19.1 / 1.13.0 / 2.11.1 | Apache 2.0 |
| Material Icons Extended | 1.7.8 | Apache 2.0 |
| Kotlin Coroutines | 1.10.2 | Apache 2.0 |
| OkHttp | 4.12.1 | Apache 2.0 |
| Bouncy Castle (bcprov-jdk18on) | 1.87 | MIT |
| secp256k1-kmp (ACINQ, JNI, mit libsecp256k1) | 0.26.0 | Apache 2.0 / MIT |
| stream-webrtc-android | 1.3.10 | BSD-3-Clause / Apache 2.0 |
| ZXing Core | 3.5.3 | Apache 2.0 |
| AndroidX CameraX (camera2, lifecycle, view) | 1.4.2 | Apache 2.0 |

Weitere indirekte Abhängigkeiten (alle Apache 2.0): Kotlin Standard Library, Okio 3.6.0, Guava ListenableFuture,
JSpecify, JetBrains Annotations.

Die vollständigen Lizenztexte und Copyright-Hinweise liegen in der App unter
`app/src/main/assets/licenses/` (`NOTICES.txt`, `apache-2.0.txt`, `bouncycastle-mit.txt`, `libsecp256k1-mit.txt`,
`webrtc-bsd-3-clause.txt`, `webrtc-third-party.txt`) und sind unter **Einstellungen → Info → Open-Source-Lizenzen** einsehbar.
Der NOTICE-Hinweis von OkHttp (Public Suffix List, MPL 2.0) ist enthalten.

Referenzierte Standards: NIP-01, NIP-17, NIP-40, NIP-44, NIP-59, NIP-78 (Nostr), BIP-340, BIP-173, Signal X3DH und Double Ratchet,
RFC 6238, RFC 7539, RFC 5869, RFC 9106 (Argon2), Blossom BUD-01/02.

---

## 20. Versionshistorie

| Version | Build | Änderungen |
|---|---|---|
| 1.5.0 | 11 | Forward Secrecy als Option (X3DH + Double Ratchet); Gruppenbeitritt nur mit geprüfter Kette bis zum Gründer; Kontoumzug auf eine neue ID für ältere Konten; libsecp256k1 statt eigener BigInteger-Arithmetik; Geheimnisse nicht mehr als String im Speicher; Medien nur im Arbeitsspeicher; Verlauf in Blöcken gespeichert; Zeitstempel begrenzt; Fehlversuchssperre dauerhaft (auch für falsche Passwörter); keine Logs im Release; STUN einstellbar; Entfernte erhalten keine Mitgliederliste; QR-Code immer scanbar |
| 1.4.1 | 10 | Sicherheitsupdate: zufällige Zeitstempel für Lesebestätigungen und Anrufsignale, Medien zuerst über eigene Blossom-Server, Warnung vor dem 2FA-Link, zwei Keystore-Schlüssel (geschützt/Empfang), Warnung bei schwachem Passwort, Begrenzung der Anmeldeversuche |
| 1.4.0 | 9 | Gruppenchats mit signierten Admin-Rechten (NIP-17-Fan-out, bis 32 Mitglieder, 5 Admins); stärkere Schlüsselableitung (Argon2id 128 MB) und strengere Passwortprüfung für neue Konten; Dateien beliebigen Typs; QR-Scanner für Kontakt-IDs; Chat-Menü in der Chatliste (umbenennen nur lokal, löschen); Spam-Limits und Blockieren; englische Oberfläche und README; APK pro Prozessortyp (~22 statt 96 MB); schnellere Wiederverbindung zu Relays; Abhängigkeiten aktualisiert; Warnung bei Anrufen mit Tor ohne TURN |
| 1.3.0 | 8 | Sprachnachrichten; Nachrichten für mich oder für alle löschen; Lesebestätigungen (✓✓, abschaltbar) und Zähler für Ungelesenes; optionaler Hintergrundempfang mit Akku-Hinweis, Neustart nach Handy-Neustart/Update; eingehende Anrufe klingeln auch bei geschlossener App; gebündelter Herzschlag und sofortige Neuverbindung bei Netzwechsel; spät bestätigte Nachrichten wechseln von ⚠ auf ✓; Tastatur verdeckt beim Anruf nicht mehr die Knöpfe |
| 1.2.3 | 7 | Sprach- und Videoanrufe repariert (doppelt verarbeitetes Anrufsignal); ICE-Kandidaten vor dem Angebot gehen nicht mehr verloren; Verbindungs-Zeitlimit; Netzwerkzeit für Anrufsignale |
| 1.2.2 | 6 | Sicherheitsupdate: 2FA lässt sich nicht mehr per Login im Flugmodus überspringen; „Konto erstellen“ überschreibt kein bestehendes Konto mehr; Prüfung empfangener Mediendaten (Pfadmanipulation, Größenlimit); Bilder aus Nachrichtenanfragen erst nach Tippen; zu lange Nachrichten werden abgelehnt statt zu hängen; mit Tor wird TURN erzwungen; ehrlichere Beschreibung der 2FA-Grenzen |
| 1.2.1 | 5 | Absturz beim Start (R8) behoben; Medien-Server auf Server umgestellt, die verschlüsselte Dateien annehmen; 2FA gleicht falsch gehende Geräteuhr per Netzwerkzeit aus; im Emulator mit Android 17 getestet |
| 1.2.0 | 4 | Ausrichtung als nicht-kommerzielles Open-Source-Hobbyprojekt (Apache 2.0, GitHub Releases): überarbeitete Nutzungsbedingungen (Eigenverantwortung der Nutzer, keine Gewährleistung, Haftung nach §§ 521, 523, 524 BGB), Datenschutzhinweise ohne Verantwortlichen-Angaben, Impressum entfernt, Zustimmung bei jeder Anmeldung, README/LICENSE/NOTICE/SECURITY.md, lokale Release-Signatur |
| 1.1.1 | 3 | Nutzungsbedingungen, Datenschutzerklärung und Impressum in der App; Zustimmung bei Kontoerstellung; vollständige Open-Source-Lizenztexte und Copyright-Hinweise in der App; realistischere Formulierungen zu Anonymität und Sicherheit |
| 1.1.0 | 2 | Neues App-Logo (adaptives Icon inkl. Monochrom), Logo im Login, eigenes Benachrichtigungssymbol, Info-Bereich in den Einstellungen mit Version, Geräte-, Sicherheitsinfos und Open-Source-Lizenzen |
| 1.0 | 1 | Erste Version: Anmeldung per Name/Passwort, 2FA, verschlüsselter Text-, Bild- und Videoversand, Sprach- und Videoanrufe, dezentrale Speicherung über Nostr und Blossom |

---

## 21. Rechtliches

> **Hinweis:** Dieser Abschnitt beschreibt die rechtliche Ausrichtung nach bestem Wissen, ist aber
> **keine Rechtsberatung**. Eine vollständige rechtliche Absicherung kann nicht garantiert werden.
> Bei Unsicherheiten sollte eine Rechtsanwältin oder ein Rechtsanwalt hinzugezogen werden.

### 21.1 Modell: nicht-kommerzielles Open-Source-Hobbyprojekt
Conversa wird als **kostenlose Open-Source-Software unter der Apache License 2.0** über **GitHub Releases**
verbreitet. Die Entwickler
- betreiben **keine Server** (keine Relays, keine Medien-Server, keinen TURN-Server) und damit keinen
  Kommunikations- oder Hosting-Dienst,
- haben **keinen Zugriff** auf Konten, Nachrichten oder Dateien und können Inhalte weder einsehen
  noch sperren,
- erheben über die App **keine personenbezogenen Daten**.

Rechtlich entspricht das der Weitergabe eines **neutralen Software-Werkzeugs**, vergleichbar mit einem
E-Mail-Programm oder Webbrowser. Für Inhalte, die Nutzer damit versenden, sind die Nutzer selbst
verantwortlich.

### 21.2 Haftung (§§ 521, 523, 524 BGB)
Ein pauschaler Haftungsausschluss („Ich hafte für nichts“) ist in Deutschland unwirksam. Die
unentgeltliche Überlassung wird aber rechtlich ähnlich wie eine **Schenkung** behandelt. Daraus folgt
eine gesetzliche Haftungsprivilegierung, auf die sich die Nutzungsbedingungen stützen:
- **§ 521 BGB:** Haftung nur für **Vorsatz und grobe Fahrlässigkeit**.
- **§§ 523, 524 BGB:** Haftung für Rechts- und Sachmängel nur bei **arglistigem Verschweigen**.
- Zusätzlich schließt die **Apache License 2.0** (Abschnitte 7 und 8) Gewährleistung und Haftung im
  gesetzlich zulässigen Umfang aus.
- Unberührt bleiben zwingende Haftungen (z. B. Vorsatz, Verletzung von Leben, Körper, Gesundheit).

### 21.3 Eigenverantwortung der Nutzer
Die Nutzungsbedingungen (`assets/legal/nutzungsbedingungen.txt`) legen fest:
- Conversa ist ein neutrales Werkzeug für **legale** Kommunikation; rechtswidrige Nutzung ist untersagt.
- **Jede Person ist allein verantwortlich** für ihre Inhalte, die Wahl der Server und die Einhaltung der
  Gesetze; die Entwickler machen sich fremde Inhalte nicht zu eigen.
- Freistellung der Entwickler von Ansprüchen Dritter bei rechtswidriger Nutzung (soweit zulässig).
- Keine Gewährleistung, keine Verfügbarkeitszusage, kein Notruf, Nutzung auf eigenes Risiko.

Die Zustimmung wird **bei jeder Anmeldung** per Kontrollkästchen eingeholt, also auch bei der
Anmeldung mit einem bestehenden Konto auf einem neuen Gerät.

### 21.4 Impressum
Eine Impressumspflicht nach § 5 DDG besteht für **geschäftsmäßige, in der Regel gegen Entgelt**
angebotene digitale Dienste. Ein rein privates, nicht-kommerzielles Hobbyprojekt ohne
Gewinnerzielungsabsicht fällt nach überwiegender Auffassung **nicht** darunter. Conversa enthält daher
**kein Impressum**.

Offen ist, ob für das öffentliche GitHub-Repository eine Anbieterkennzeichnung nach **§ 18 Abs. 1 MStV**
(Name und Anschrift bei Telemedien, die nicht ausschließlich persönlichen oder familiären Zwecken dienen) nötig
ist. Das ist für Repositories auf fremden Plattformen nicht geklärt und sollte anwaltlich geprüft werden.

Das kann sich ändern, wenn das Projekt geschäftsmäßig wird, z. B. durch Werbung, kostenpflichtige
Funktionen, regelmäßige Einnahmen (auch über Spendenplattformen) oder die Nutzung zur Werbung für eigene
berufliche Leistungen. Dann sollte die Frage neu geprüft werden.

### 21.5 Datenschutz
Da die Entwickler keine personenbezogenen Daten erheben oder verarbeiten, enthält die App
**Datenschutzhinweise** zur Transparenz (`assets/legal/datenschutz.txt`) statt einer klassischen
Datenschutzerklärung mit Verantwortlichen-Angaben. Sie erklären, was lokal gespeichert wird und welche
Daten die App im Auftrag der Nutzer an **Server Dritter** überträgt (Relays, Blossom, STUN, GitHub beim
Download). Kontakt erfolgt über die Issues des GitHub-Repositories, ohne Veröffentlichung persönlicher
Anschriften.

### 21.6 Produkthaftung & Cyber Resilience Act
- Die neue EU-Produkthaftungsrichtlinie (EU) 2024/2853 bezieht Software ein, nimmt aber
  **freie und quelloffene Software, die außerhalb einer Geschäftstätigkeit entwickelt oder
  bereitgestellt wird**, ausdrücklich aus.
- In Deutschland setzt das neue Produkthaftungsgesetz die Richtlinie um (gilt ab 9. Dezember 2026), mit derselben
  Ausnahme für nicht-kommerzielle Open-Source-Software.
- Der Cyber Resilience Act (EU) 2024/2847 gilt für Produkte, die im Rahmen einer **Geschäftstätigkeit**
  auf den Markt gebracht werden; nicht-kommerzielle Open-Source-Software ist davon ausgenommen.
- Beide Ausnahmen setzen voraus, dass das Projekt **nicht kommerziell** bleibt.

### 21.7 Open-Source-Lizenzen
- Eigener Code: **Apache License 2.0** (`LICENSE`, `NOTICE` im Repository).
- Drittkomponenten: vollständige Lizenztexte und Copyright-Hinweise in `app/src/main/assets/licenses/`
  und in der App unter **Einstellungen → Info → Open-Source-Lizenzen**.
- Die in der nativen WebRTC-Bibliothek enthaltenen Komponenten wurden durch Analyse der Bibliothek ermittelt (BoringSSL, Abseil, Opus, libvpx, libaom, dav1d, libyuv, libsrtp, Protocol Buffers lite, libevent, CRC32C, PFFFT, RNNoise, LLVM libc++/libc++abi sowie WebRTC-interne Komponenten). Ihre vollständigen Lizenz- und Patenttexte, übernommen aus den offiziellen Quellen, stehen in `app/src/main/assets/licenses/webrtc-third-party.txt`.

### 21.8 Empfehlungen, damit die Absicherung trägt
1. **Nicht kommerzialisieren:** keine Werbung, keine kostenpflichtigen Funktionen, keine regelmäßigen
   Einnahmen.
2. **Keine eigenen Server betreiben.** Wer selbst Relays, Medien- oder TURN-Server öffentlich anbietet,
   wird Hosting-Anbieter mit eigenen Pflichten (z. B. nach dem Digital Services Act).
3. **Neutral bewerben:** Die App nicht für rechtswidrige Zwecke anpreisen (z. B. „nicht
   rückverfolgbar für …“). Die Beschreibung im README ist bewusst sachlich gehalten.
4. **Sicherheitsmeldungen ernst nehmen** (`SECURITY.md`) und bekannte schwere Lücken nicht verschweigen.
   Arglistiges Verschweigen hebt die Haftungsprivilegierung auf.
5. **Signaturschlüssel geheim halten:** `keystore.properties` und `*.jks` sind in `.gitignore`
   eingetragen und dürfen nie veröffentlicht werden.
6. Release-APKs mit **SHA-256-Prüfsumme** in den Release-Notizen veröffentlichen.

### 21.9 Dateien für das GitHub-Repository
| Datei | Zweck |
|---|---|
| `README.md` | Projektbeschreibung (Englisch) mit deutlichem Haftungs- und Nutzungshinweis |
| `README.de.md` | Projektbeschreibung (Deutsch) |
| `LICENSE` | Apache License 2.0 |
| `NOTICE` | Copyright und Verweis auf Drittlizenzen |
| `SECURITY.md` | Vertrauliches Melden von Sicherheitslücken |
| `DOKUMENTATION.md` | diese Dokumentation |
| `.gitignore` | schließt Signaturschlüssel, `keystore.properties` und `local.properties` aus |

