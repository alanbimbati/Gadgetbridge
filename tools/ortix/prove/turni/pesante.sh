#!/bin/bash
# Posto 2 condiviso: attende, controlla RAM e batteria, esegue, rilascia sempre il proprio blocco.
L=/tmp/ortix-lavoro-pesante-2.lock; W=$HOME/.cache/ortix-sw
mem(){ awk '/MemAvailable/{print int($2/1048576)}' /proc/meminfo; }
while [ -n "$(find $W/ultimo -mmin -10 2>/dev/null)" ]; do sleep 5; done
until mkdir "$L" 2>/dev/null; do sleep 2; [ $SECONDS -gt 4500 ] && { echo "coda: tempo scaduto senza turno, nulla eseguito"; exit 75; }; done
echo OrtixSmartwatch > "$L/chi"
trap '[ "$(cat $L/chi 2>/dev/null)" = OrtixSmartwatch ] && rm -r "$L" && touch $W/ultimo' EXIT
trap 'exit 130' INT TERM
for i in $(seq 60); do
  ram=$(mem); bat=$(cat /sys/class/power_supply/BAT*/capacity | head -1)
  [ "$ram" -ge 10 ] && [ "$bat" -gt 40 ] && break; [ $i = 60 ] && { echo "RAM $ram batteria $bat: rinuncio"; exit 75; }; sleep 5
done
echo "blocco preso $(date +%T), RAM $ram GB, batteria $bat"
"$@" & figlio=$!
while kill -0 $figlio 2>/dev/null; do
  [ "$(mem)" -lt 5 ] && { echo "memoria sotto 5 GiB: mi fermo"; pkill -TERM -P $figlio; sleep 90; kill $figlio 2>/dev/null; }; sleep 5
done
wait $figlio; r=$?; echo "blocco lasciato $(date +%T), esito $r"; exit $r
