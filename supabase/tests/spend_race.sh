#!/usr/bin/env bash
# 40 connections each try to reserve $0.10 of a $1.00 limit at once: exactly 10 may succeed.
set -euo pipefail
user=00000000-0000-0000-0000-0000000000cc
psql -v ON_ERROR_STOP=1 -q -c "INSERT INTO auth.users (id) VALUES ('$user')"
out="$(mktemp)"
for _ in $(seq 1 40); do
  psql -v ON_ERROR_STOP=1 -At -c "SELECT public.reserve_ai_spend('$user', 'openai', 0.10, 1.00) IS NOT NULL" >> "$out" &
done
wait
got="$(grep -c '^t$' "$out")"
psql -v ON_ERROR_STOP=1 -q -c "DELETE FROM auth.users WHERE id = '$user'"
echo "$got of $(wc -l < "$out") reservations fitted"
test "$got" = 10 && test "$(wc -l < "$out")" = 40
