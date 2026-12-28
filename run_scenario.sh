#!/usr/bin/env bash
# Usage : ./run_scenario.sh [AFTER_JOURNAL|BEFORE_JOURNAL|MID_APPLY|TORN_WRITE]   (défaut : AFTER_JOURNAL)
# Sous Windows : Git Bash ou WSL. Prérequis : JDK 17+.
export LC_ALL=C.UTF-8
cd "$(dirname "$0")"
POINT=${1:-AFTER_JOURNAL}
mkdir -p out && javac -d out src/*.java controller/*.java || exit 1
D="logs/$POINT"; rm -rf "$D" "$D-faulty"; export LOGDIR="$D"

wait_port() { for _ in $(seq 1 80); do (echo > /dev/tcp/127.0.0.1/6300) 2>/dev/null && return; sleep 0.1; done; }
client() { java -cp out TestClient "$@"; }

case $POINT in
  AFTER_JOURNAL|MID_APPLY) EXP1="A=70 B=80 (le virement était déjà enregistré)";;
  *)                       EXP1="A=100 B=50 (rien d'enregistré)";;
esac
echo "=== Scénario : arrêt du serveur à $POINT ==="
echo "ATTENDU étape 1 : le client ne reçoit AUCUNE réponse"
echo "ATTENDU étape 2 : $EXP1"
echo "ATTENDU étape 3 : OK|TX|TX_ORION_927|A=70|B=80, un seul effet au total"
echo "ATTENDU étape 4 : ERR|ID_COLLISION, soldes inchangés"
echo "ATTENDU final   : A=60 B=90, total 150"

echo; echo "--- 1. serveur avec CRASH_AT=$POINT, envoi de TX_ORION_927 A->B 30"
CRASH_AT=$POINT java -cp out ServerP3 & P=$!; wait_port
client "TX|TX_ORION_927|A|B|30"
wait $P 2>/dev/null

echo; echo "--- 2. redémarrage normal (rejeu du journal), soldes"
java -cp out ServerP3 & P=$!; wait_port
client "BAL|A" "BAL|B"

echo; echo "--- 3. relance identique"
client "TX|TX_ORION_927|A|B|30"
echo; echo "--- 4. même identifiant, montant 35"
client "TX|TX_ORION_927|A|B|35"
echo; echo "--- 5. autre virement concurrent de la reprise"
client "TX|TX_AUTRE|A|B|10" "DUMP"
sleep 0.3; kill $P; wait $P 2>/dev/null

echo; java -cp out Controller "$D"
RC=$?

echo; echo "--- Preuve de détection : on double une ligne du journal à la main"
cp -r "$D" "$D-faulty"
grep -m1 '|OK|TX|' "$D/journal.log" >> "$D-faulty/journal.log"
java -cp out Controller "$D-faulty" | tail -4
exit $RC
