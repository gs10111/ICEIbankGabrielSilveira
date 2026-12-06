#!/bin/bash
set -e
RAIZ="$(cd "$(dirname "$0")" && pwd)"

for arquivo in "$RAIZ/.env.local" "$RAIZ/.env"; do
  if [ -f "$arquivo" ]; then
    set -a; . "$arquivo"; set +a
  fi
done
if [ -z "${TOKEN_INTERNO:-}" ]; then
  echo "ERRO: defina TOKEN_INTERNO (no .env da raiz): o segredo compartilhado entre as agencias." >&2
  exit 1
fi
if [ -z "${RABBITMQ_URL:-}" ]; then
  echo "ERRO: defina RABBITMQ_URL (ou crie .env.local na raiz) com a URL AMQP do broker." >&2
  echo "      export RABBITMQ_URL='amqps://usuario:senha@host.cloudamqp.com/vhost'" >&2
  exit 1
fi
echo "broker: $(echo "$RABBITMQ_URL" | sed -E 's|://([^:/]+):[^@]*@|://\1:***@|')"

cd "$RAIZ/agencia"

[ -f target/iceibank-agencia-1.0.0.jar ] || mvn -q -DskipTests package

for i in 0 1 2; do
  porta=$((4016 + i))
  AGENCIA_ID=$i SERVER_PORT=$porta RABBITMQ_URL="$RABBITMQ_URL" TOKEN_INTERNO="$TOKEN_INTERNO" \
      setsid java -jar target/iceibank-agencia-1.0.0.jar \
      > "/tmp/iceibank-agencia-$i.log" 2>&1 < /dev/null &
  echo "agencia $i  ->  http://localhost:$porta   (log: /tmp/iceibank-agencia-$i.log)"
done

echo "aguardando subir..."
for _ in $(seq 1 20); do
  sleep 2
  no_ar=0
  for porta in 4016 4017 4018; do
    curl -s -o /dev/null --max-time 2 "http://localhost:$porta/status" && no_ar=$((no_ar + 1))
  done
  if [ "$no_ar" -eq 3 ]; then
    echo "as 3 agencias estao no ar."
    exit 0
  fi
done

echo "ERRO: apenas $no_ar de 3 agencias subiram. Confira /tmp/iceibank-agencia-*.log" >&2
exit 1
