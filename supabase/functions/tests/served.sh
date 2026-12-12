#!/usr/bin/env bash
# The gateway turns away strangers; a signed-in user gets through; the built-in search model answers.
set -euo pipefail
chat="$API_URL/functions/v1/chat"
call() { curl -s -m 60 -o /tmp/out -w '%{http_code}' -X POST "$chat" -H 'Content-Type: application/json' "$@"; }
for _ in $(seq 1 30); do [ "$(call -d '{}')" = 401 ] && break; sleep 2; done

expect() { [ "$1" = "$2" ] || { echo "$3: expected $2, got $1: $(head -c 400 /tmp/out)"; exit 1; }; echo "ok - $3"; }
expect "$(call -d '{"action":"chats"}')" 401 "no login"
expect "$(call -H "Authorization: Bearer $ANON_KEY" -d '{"action":"chats"}')" 401 "the app's public key isn't a login"

email="served-$RANDOM@example.com"
curl -s -X POST "$API_URL/auth/v1/admin/users" -H "apikey: $SERVICE_ROLE_KEY" -H "Authorization: Bearer $SERVICE_ROLE_KEY" \
  -H 'Content-Type: application/json' -d "{\"email\":\"$email\",\"password\":\"fixture-pass-1\",\"email_confirm\":true}" > /tmp/user
user="$(jq -r .id /tmp/user)"
token="$(curl -s -X POST "$API_URL/auth/v1/token?grant_type=password" -H "apikey: $ANON_KEY" -H 'Content-Type: application/json' \
  -d "{\"email\":\"$email\",\"password\":\"fixture-pass-1\"}" | jq -r .access_token)"
me=(-H "Authorization: Bearer $token")
expect "$(call "${me[@]}" -d '{"action":"chats"}')" 200 "signed in"
expect "$(call "${me[@]}" -d '{"action":"settings"}')" 200 "settings"
expect "$(call "${me[@]}" -d "{\"action\":\"ask\",\"id\":\"$(uuidgen)\",\"chat_id\":\"$(uuidgen)\",\"text\":\"hi\"}")" 200 "a question"
grep -q '"code":"no_key"' /tmp/out && echo "ok - says a key is needed"

psql "$DB_URL" -v ON_ERROR_STOP=1 -q -c "INSERT INTO notes (user_id, title, summary, status) VALUES ('$user', 'Pasta', 'How to cook fresh pasta at home', 'done')"
expect "$(call "${me[@]}" -d '{"action":"prepare"}')" 200 "meaning search is prepared"
[ "$(psql "$DB_URL" -At -c "SELECT vector_dims(embedding) FROM note_vectors WHERE user_id = '$user'")" = 384 ]
echo "ok - the built-in model gives 384 numbers"
