#!/usr/bin/env bash
# Runs the built image the way a host would and checks it end to end (CI job "container"):
#   1. started without settings, it exits with the list of what's missing;
#   2. with PostgreSQL and a mail server it serves pages, a sign-up reaches the mail server and
#      the cookies are Secure; whoever is remembered is still logged in after a restart;
#   3. the demo refuses to start with prod, a real deployment has none of its accounts, and on its
#      own it serves its logins;
#   4. behind a private-network proxy, the client IP comes from X-Forwarded-For (login limits).
# Usage: bash scripts/container-smoke.sh <image>
set -euo pipefail

image=${1:?usage: container-smoke.sh <image>}
net=lendloop-smoke
app=http://127.0.0.1:8080
email=smoke@example.com

cleanup() {
	docker logs lendloop-app > app.log 2>&1 || true
	docker rm -f lendloop-app lendloop-demo lendloop-db lendloop-mail > /dev/null 2>&1 || true
	docker network rm "$net" > /dev/null 2>&1 || true
}
trap cleanup EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

echo "== 1. no settings: refuses to start"
if timeout 120 docker run --rm "$image" > bare.log 2>&1; then
	fail "the container started without any settings"
fi
for name in SPRING_DATASOURCE_URL SPRING_MAIL_HOST BASE_URL UNSUBSCRIBE_SECRET; do
	grep -q "$name" bare.log || { cat bare.log; fail "the startup error doesn't name $name"; }
done
echo "ok: exited and named all four settings"

echo "== 2. PostgreSQL + Mailpit"
docker network create "$net" > /dev/null
docker run -d --name lendloop-db --network "$net" -e POSTGRES_DB=lendloop -e POSTGRES_USER=lendloop \
	-e POSTGRES_PASSWORD=smoke postgres:18-alpine > /dev/null
docker run -d --name lendloop-mail --network "$net" -p 127.0.0.1:8025:8025 axllent/mailpit:v1.33 > /dev/null
docker run -d --name lendloop-app --network "$net" -p 127.0.0.1:8080:8080 --memory 512m \
	-e SPRING_DATASOURCE_URL=jdbc:postgresql://lendloop-db:5432/lendloop \
	-e SPRING_DATASOURCE_USERNAME=lendloop -e SPRING_DATASOURCE_PASSWORD=smoke \
	-e SPRING_MAIL_HOST=lendloop-mail -e SPRING_MAIL_PORT=1025 \
	-e BASE_URL=https://lendloop.example \
	-e UNSUBSCRIBE_SECRET="$(openssl rand -base64 32)" \
	"$image" > /dev/null

for _ in $(seq 1 60); do
	curl -fsS -o /dev/null "$app/login" 2>/dev/null && break
	sleep 2
done
curl -fsS -o /dev/null "$app/login" || fail "the app didn't answer /login within 2 minutes"

# curl won't send a Secure cookie over plain http, so the cookies are passed by hand.
cookie_from() { # <name>, headers on stdin: "name=value", only if the cookie is Secure
	grep -iE "^set-cookie: $1=[^;]+;.*Secure" | tail -1 | sed -E 's/^[^ ]+ ([^;]+);.*/\1/' || true
}
headers=$(curl -fsS -D - -o register.html "$app/register")
form=$(cookie_from __Host-lendloop-csrf <<< "$headers")
[ -n "$form" ] || { echo "$headers"; fail "no Secure cookie with the CSRF token"; }
csrf=$(grep -oE 'name="_csrf" value="[^"]+"' register.html | head -1 | sed -E 's/.*value="([^"]+)"/\1/')
[ -n "$csrf" ] || fail "no CSRF token on /register"

status=$(curl -sS -o /dev/null -w '%{http_code}' -H "Cookie: $form" "$app/register" \
	--data-urlencode "_csrf=$csrf" --data-urlencode "email=$email" --data-urlencode "displayName=Smoke" \
	--data-urlencode "password=correct horse battery" --data-urlencode "confirmPassword=correct horse battery")
[ "$status" = 302 ] || fail "sign-up answered $status, expected a redirect to /login"

# Output is read into a variable first: with pipefail, `curl | grep -q` can fail when grep stops early.
inbox=""
for _ in $(seq 1 15); do
	inbox=$(curl -fsS http://127.0.0.1:8025/api/v1/messages || true)
	grep -q "$email" <<< "$inbox" && break
	sleep 1
done
grep -q "$email" <<< "$inbox" || { echo "$inbox"; fail "no confirmation email in Mailpit"; }
echo "ok: pages served, Secure cookie, sign-up stored in PostgreSQL and its email sent"

headers=$(curl -sS -D - -o /dev/null -H "Cookie: $form" "$app/login" --data-urlencode "_csrf=$csrf" \
	--data-urlencode "email=$email" --data-urlencode "password=correct horse battery" --data-urlencode "remember=on")
session=$(cookie_from JSESSIONID <<< "$headers")
remembered=$(cookie_from __Host-lendloop-login <<< "$headers")
[ -n "$session" ] && [ -n "$remembered" ] || { echo "$headers"; fail "a login didn't set both cookies as Secure"; }
docker restart lendloop-app > /dev/null
for _ in $(seq 1 60); do
	curl -fsS -o /dev/null "$app/login" 2>/dev/null && break
	sleep 2
done
status=$(curl -sS -o /dev/null -w '%{http_code}' -H "Cookie: $session" "$app/items")
[ "$status" = 302 ] || fail "the session outlived the restart ($status), so the next check would prove nothing"
status=$(curl -sS -o /dev/null -w '%{http_code}' -H "Cookie: $session; $remembered" "$app/items")
[ "$status" = 200 ] || fail "a remembered login didn't survive the restart ($status)"
echo "ok: a remembered login survives a restart"

echo "== 3. the demo stays out of production"
users=$(docker exec lendloop-db psql -U lendloop -d lendloop -tAc "select string_agg(email, ',') from app_user")
[ "$users" = "$email" ] || fail "expected only the signed-up user in the database, found: $users"
page=$(curl -fsS "$app/login")
if grep -q "demo-only-password" <<< "$page"; then fail "the prod login page shows the demo logins"; fi
if timeout 120 docker run --rm -e SPRING_PROFILES_ACTIVE=demo,prod "$image" > both.log 2>&1; then
	fail "the container started with demo and prod together"
fi
grep -q "demo profile" both.log || { cat both.log; fail "the startup error doesn't name the demo profile"; }
docker run -d --name lendloop-demo -p 127.0.0.1:8081:8080 -e SPRING_PROFILES_ACTIVE=demo "$image" > /dev/null
page=""
for _ in $(seq 1 60); do
	page=$(curl -fsS http://127.0.0.1:8081/login 2>/dev/null) && break
	sleep 2
done
grep -q "anna@lendloop.example" <<< "$page" || fail "the demo's login page doesn't show its logins"
echo "ok: only the signed-up user under prod, demo+prod refused, the demo runs on its own"

echo "== 4. client IP from X-Forwarded-For"
# Requests reach the container from Docker's gateway (172.16.0.0/12, a private network), like a
# host's proxy. Six wrong passwords for one address trip the per-address limit (5), and the
# refusal is logged with the client IP.
for _ in $(seq 1 6); do
	curl -sS -o /dev/null -H "Cookie: $form" -H "X-Forwarded-For: 203.0.113.7" "$app/login" \
		--data-urlencode "_csrf=$csrf" --data-urlencode "email=$email" --data-urlencode "password=wrong password"
done
log=$(docker logs lendloop-app 2>&1)
grep -q "Refused a login from 203.0.113.7" <<< "$log" \
	|| { grep "Refused a login" <<< "$log" || true; fail "the login-limit log line doesn't show the forwarded IP"; }
echo "ok: the forwarded client IP is used"
