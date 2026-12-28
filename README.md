P3 – Transaction fantôme (mini-banque TCP fiable)

Binôme : Rihab Zid et Zaineb Kaibi
lien de video : https://drive.google.com/file/d/1zzlRlzjt3wnGkuYGzWkN4gYOsIhnd8mF/view?usp=sharing

Sujet

Prolonger la mini-banque TCP du TP : un virement enregistré doit rester correct après un arrêt du serveur et un nouvel envoi du client. Une relance identique rend le résultat enregistré, sans second débit. Un identifiant réutilisé avec un montant ou un destinataire différent est refusé. Un contrôleur indépendant vérifie l'unicité des débits, les soldes et la conservation du total.

Tout est fictif et local (127.0.0.1, port 6300). Java standard uniquement. JDK 17 ou plus requis (JDK 21 testé). Un JDK 8 ne compile pas le projet (record, try (s)).

Structure
src/Ledger.java        registre des comptes + journal durable (cœur du projet)
src/Crash.java         points d'arrêt de test (variable CRASH_AT)
src/ServerP3.java      serveur TCP (parser, validation, exécution, réponse)
src/TestClient.java    client de test, écrit l'historique des demandes
src/Tests.java         tests automatisés
controller/Controller.java   contrôleur indépendant (ne dépend d'aucune classe du serveur)
run_scenario.sh        scénario complet pour Linux / macOS / Git Bash / WSL
logs/demo, logs/demo2  journaux d'exemple reproductibles (AFTER_JOURNAL et BEFORE_JOURNAL)
Compilation

Windows PowerShell (dans le dossier P3) :

mkdir out
javac -d out (Get-ChildItem src,controller -Filter *.java).FullName
java -cp out Tests

Linux / macOS / Git Bash :

mkdir -p out && javac -d out src/*.java controller/*.java
java -cp out Tests

Résultat attendu des tests : 14 réussis, 0 échecs.

Lancer le scénario TX_ORION_927 (Windows PowerShell, deux fenêtres)

État initial : A = 100, B = 50.

Fenêtre 1 : serveur qui va s'arrêter après l'enregistrement

Remove-Item -Recurse -Force logs\demo -ErrorAction SilentlyContinue
$env:LOGDIR="logs\demo"; $env:CRASH_AT="AFTER_JOURNAL"
java -cp out ServerP3

Fenêtre 2 : premier envoi (aucune réponse attendue)

$env:LOGDIR="logs\demo"
java -cp out TestClient "TX|TX_ORION_927|A|B|30"

Fenêtre 1 : redémarrage sans arrêt programmé

$env:CRASH_AT=""
java -cp out ServerP3

Fenêtre 2 : relances

java -cp out TestClient "BAL|A" "BAL|B" "TX|TX_ORION_927|A|B|30" "TX|TX_ORION_927|A|B|35" "TX|TX_AUTRE|A|B|10" "DUMP"

Contrôleur (après Ctrl+C sur le serveur) :

java -cp out Controller logs\demo

Pour le second scénario (BEFORE_JOURNAL), même procédure avec $env:LOGDIR="logs\demo2" et $env:CRASH_AT="BEFORE_JOURNAL".

Preuve de détection (le contrôleur repère un double enregistrement) :

Copy-Item -Recurse logs\demo logs\demo-faulty
Get-Content logs\demo\journal.log | Select-Object -First 1 | Add-Content logs\demo-faulty\journal.log
java -cp out Controller logs\demo-faulty

Sous Linux / Git Bash : ./run_scenario.sh AFTER_JOURNAL (ou BEFORE_JOURNAL, MID_APPLY, TORN_WRITE) fait tout automatiquement.

Protocole (une ligne UTF-8 terminée par LF, 512 octets maximum)
BAL|A                      -> OK|BAL|A|100
TX|id|from|to|montant      -> OK|TX|id|from=solde|to=solde   ou   ERR|code
DUMP                       -> OK|DUMP|A=..|B=..

Codes d'erreur : MALFORMED, UNKNOWN_ACCOUNT, SAME_ACCOUNT, BAD_AMOUNT, INSUFFICIENT_FUNDS, ID_COLLISION, BUSY. Les soldes sont tenus côté serveur uniquement. Le transfert est atomique (débit et crédit indissociables).

Règle de reprise
Dans Ledger.transfer, sous un seul verrou : test d'unicité de l'identifiant, décision, écriture dans journal.log puis fsync, application en mémoire, et seulement ensuite la réponse.
Une ligne de journal : id|from|to|montant|timestamp|réponse|#END. Les refus (fonds insuffisants, etc.) sont aussi journalisés.
Au démarrage, le journal est rejoué : seules les lignes complètes (terminées par LF et #END) sont appliquées. Tout ce qui suit le dernier LF (écriture coupée) est ignoré puis supprimé, pour ne pas souder la ligne suivante.
Relance identique (même id, mêmes données) : la réponse enregistrée est renvoyée, aucun nouvel effet. Même id avec des données différentes : ERR|ID_COLLISION.
Points d'arrêt (CRASH_AT, arrêt brutal par Runtime.halt)
Point	État au moment de l'arrêt	Soldes après redémarrage	Effet de la relance
BEFORE_JOURNAL	rien d'enregistré	A=100, B=50	exécute le virement une fois
TORN_WRITE	demi-ligne sans #END	A=100, B=50 (ligne ignorée)	exécute le virement une fois
MID_APPLY	journal complet, mémoire pas à jour	A=70, B=80	renvoie le résultat enregistré
AFTER_JOURNAL	tout enregistré, réponse non envoyée	A=70, B=80	renvoie le résultat enregistré

Dans les quatre cas le client reçoit NO_REPLY : le silence ne dit rien sur l'état réel du virement.

Résultats du cas de test (arrêt à AFTER_JOURNAL)
Étape	Attendu	Observé
1. envoi de TX_ORION_927 (A→B, 30)	aucune réponse	NO_REPLY
2. redémarrage	A=70, B=80	A=70, B=80 (journal_rejoue=1)
3. relance identique	OK|TX|TX_ORION_927|A=70|B=80, soldes inchangés	identique
4. même id, montant 35	ERR|ID_COLLISION, soldes inchangés	identique
5. TX_AUTRE de 10	A=60, B=90	A=60, B=90, total 150

Avec BEFORE_JOURNAL : NO_REPLY au premier envoi, A=100 et B=50 après redémarrage, et la relance exécute le virement une seule fois (AVANT la relance : RIEN d'enregistré). Le contrôleur donne COHERENT dans les deux scénarios.

Contrôleur indépendant

Il ne lit que journal.log, requests.log (historique du client) et state.txt. Il vérifie : un seul enregistrement par identifiant, chaque effet rattaché à une demande, collision refusée, réponses reçues cohérentes avec le journal, soldes recalculés égaux aux soldes du serveur, aucun solde négatif, total conservé. Pour chaque identifiant il indique l'état avant la relance (timestamp du journal comparé à celui de la relance) et après. Sur un journal volontairement doublé il affiche DOUBLE ENREGISTREMENT et VERDICT : INCOHERENT.

Résultat à auditer

Un rapport déduit que le virement a échoué parce que le client a attendu une réponse sans en recevoir. C'est faux : avec AFTER_JOURNAL, le journal contient déjà l'effet avant la relance (A=70, B=80) ; avec BEFORE_JOURNAL il ne contient rien. Dans les deux cas le client voit le même NO_REPLY. Seuls le journal confirmé et l'historique des demandes permettent de conclure.

Tests automatisés (java -cp out Tests)

Premier virement, relance identique, collision (montant et destinataire), rejeu après redémarrage, relance après redémarrage, ligne tronquée ignorée, écriture après ligne tronquée, montant négatif, compte inconnu, fonds insuffisants, champ manquant / en trop / CR, 12 threads avec le même identifiant (un seul effet), 20 tours de 12 virements concurrents (3 acceptés, solde jamais négatif, rejeu identique).

Limites
Les clients ne sont pas authentifiés (HMAC et TLS sont hors périmètre de P3).
Le journal grandit sans compactage ; un seul serveur et un seul fichier de journal.
La durabilité repose sur fsync ; un disque qui ment sur l'écriture n'est pas couvert.
Les points d'arrêt simulent des pannes du processus, pas des pannes matérielles.

Aide extérieure
claude 