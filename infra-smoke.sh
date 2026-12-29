#!/bin/bash
# End-to-end smoke test of the running portal stack (../portal/infra-up.sh first):
# registration mails a verification
# link through microservice-email into Mailpit, the token from that mail unlocks sign-in, the
# session works against /me, the meme service serves an optimised upload, the deletion saga
# purges all three portal axes.
#   --observability   also Prometheus and Grafana (../portal/infra-up.sh --observability first)
#   --formula         also the F1 game, a separate product (../formula/formula-up.sh first)
set -euo pipefail
cd "$(dirname "$0")"

WITH_OBSERVABILITY=""
WITH_FORMULA=""
for arg in "$@"; do
    case "$arg" in
        --observability) WITH_OBSERVABILITY=1 ;;
        --formula) WITH_FORMULA=1 ;;
        *) echo "unknown argument: $arg (known: --observability, --formula)" >&2; exit 2 ;;
    esac
done

SEC=http://localhost:8080
MAIL_UI=http://localhost:8025
MEMES=http://localhost:8083
COMMENTS=http://localhost:8085
COLLECTIONS=http://localhost:8092
EMAIL_SVC=http://localhost:8082
USER_MAIL="smoke-$(date +%s)@example.com"
PASSWORD="StrongPassword1!"

step() { echo "== $*"; }
# a bare `curl -sf` that is refused ends the script without a word: say where it stopped
trap 'echo "FAIL: unexpected refusal at line $LINENO"' ERR
# elevate <access token> <action>: re-proves with the password, for an account without factors
elevate() {
    local status
    status=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/step-up" -H "Authorization: Bearer $1" \
        -H 'Content-Type: application/json' -d "{\"action\":\"$2\",\"password\":\"$PASSWORD\"}")
    [ "$status" = 200 ] || { echo "FAIL: step-up for $2 expected 200, got $status"; exit 1; }
}

step "resetting brute-force state (manual clicking may have tripped the source block)"
docker compose -p security exec -T postgres psql -q -U postgres -d security \
    -c "DELETE FROM authentication_blocks; DELETE FROM rejected_authentications;" >/dev/null 2>&1 || true

step "waiting for the services"
for url in "$SEC/health" "$MAIL_UI/api/v1/messages" "$MEMES/memes/hot" "$COMMENTS/memes/warmup/comments" "$COLLECTIONS/health"; do
    for i in $(seq 1 60); do
        curl -sf "$url" >/dev/null && break
        [ "$i" = 60 ] && { echo "FAIL: $url did not come up"; exit 1; }
        sleep 2
    done
done

step "register $USER_MAIL -> 201, verification mail lands in Mailpit"
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$USER_MAIL\",\"password\":\"$PASSWORD\"}" >/dev/null

TOKEN=""
for i in $(seq 1 30); do
    MSG_ID=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$USER_MAIL" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    if [ -n "$MSG_ID" ]; then
        TOKEN=$(curl -sf "$MAIL_UI/api/v1/message/$MSG_ID" | python3 -c \
            'import json,sys,re; t=json.load(sys.stdin)["Text"]; print(re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", t).group(1))')
        break
    fi
    sleep 1
done
[ -n "$TOKEN" ] || { echo "FAIL: no verification mail in Mailpit"; exit 1; }

step "sign-in before verification is refused with 403"
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/authenticate" \
    -H 'Content-Type: application/json' -d "{\"email\":\"$USER_MAIL\",\"password\":\"$PASSWORD\"}")
[ "$STATUS" = 403 ] || { echo "FAIL: expected 403 before verification, got $STATUS"; exit 1; }

step "verify the address with the mailed token"
curl -sf -X POST "$SEC/verify-email" -H 'Content-Type: application/json' \
    -d "{\"token\":\"$TOKEN\"}" >/dev/null

step "sign-in now succeeds and the session works against /me"
ACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$USER_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c \
    'import json,sys; print(json.load(sys.stdin)["accessToken"])')
ME=$(curl -sf "$SEC/me" -H "Authorization: Bearer $ACCESS")
echo "$ME" | grep -q "$USER_MAIL" || { echo "FAIL: /me did not return the user, got: $ME"; exit 1; }

# the dance is bound to the browser that started it, so start and callback share a cookie jar
BROWSER=$(mktemp)
trap 'rm -f "$BROWSER"' EXIT
step "social login: the OAuth dance against the stub IdP opens a session"
OAUTH_MAIL="smoke-oauth-$(date +%s)@example.com"
AUTH_URL=$(curl -s -o /dev/null -w '%{redirect_url}' -c "$BROWSER" "$SEC/oauth/google/start?return=http://localhost:8000/")
case "$AUTH_URL" in http://localhost:8091/authorize*) ;; *) echo "FAIL: /oauth/google/start did not redirect to the IdP ($AUTH_URL)"; exit 1;; esac
# the stub's automation convenience: an &email= on /authorize signs in headlessly
CALLBACK_URL=$(curl -s -o /dev/null -w '%{redirect_url}' "$AUTH_URL&email=$OAUTH_MAIL")
case "$CALLBACK_URL" in "$SEC/oauth/callback"*) ;; *) echo "FAIL: the stub did not send the browser back ($CALLBACK_URL)"; exit 1;; esac
FINAL_URL=$(curl -s -o /dev/null -w '%{redirect_url}' -b "$BROWSER" "$CALLBACK_URL")
case "$FINAL_URL" in *"#accessToken="*) ;; *) echo "FAIL: the callback handed back no token ($FINAL_URL)"; exit 1;; esac
OTOKEN=${FINAL_URL#*#accessToken=}
OME=$(curl -sf "$SEC/me" -H "Authorization: Bearer $OTOKEN")
echo "$OME" | grep -q "$OAUTH_MAIL" \
    || { echo "FAIL: /me does not know the federated user, got: $OME"; exit 1; }

step "social login (USERINFO source): the github-flavoured provider signs in through /userinfo"
PROVIDERS=$(curl -sf "$SEC/oauth/providers")
echo "$PROVIDERS" | grep -q '"github"' \
    || { echo "FAIL: /oauth/providers does not list github, got: $PROVIDERS"; exit 1; }
UINFO_MAIL="smoke-userinfo-$(date +%s)@example.com"
AUTH_URL=$(curl -s -o /dev/null -w '%{redirect_url}' -c "$BROWSER" "$SEC/oauth/github/start?return=http://localhost:8000/")
case "$AUTH_URL" in http://localhost:8091/authorize*) ;; *) echo "FAIL: /oauth/github/start did not redirect to the IdP ($AUTH_URL)"; exit 1;; esac
CALLBACK_URL=$(curl -s -o /dev/null -w '%{redirect_url}' "$AUTH_URL&email=$UINFO_MAIL")
FINAL_URL=$(curl -s -o /dev/null -w '%{redirect_url}' -b "$BROWSER" "$CALLBACK_URL")
case "$FINAL_URL" in *"#accessToken="*) ;; *) echo "FAIL: the USERINFO callback handed back no token ($FINAL_URL)"; exit 1;; esac
UTOKEN=${FINAL_URL#*#accessToken=}
UME=$(curl -sf "$SEC/me" -H "Authorization: Bearer $UTOKEN")
echo "$UME" | grep -q "$UINFO_MAIL" \
    || { echo "FAIL: /me does not know the userinfo-federated user, got: $UME"; exit 1; }

step "MFA: enrol the e-mail factor, then sign-in needs the mailed code"
MFA_MAIL="smoke-mfa-$(date +%s)@example.com"
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$MFA_MAIL\",\"password\":\"$PASSWORD\"}" >/dev/null
# verify the address (the verification link's token)
MFA_TOKEN=""
for i in $(seq 1 30); do
    MSG=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$MFA_MAIL" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$MSG" ] && { MFA_TOKEN=$(curl -sf "$MAIL_UI/api/v1/message/$MSG" | python3 -c \
        'import json,sys,re; print(re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", json.load(sys.stdin)["Text"]).group(1))'); break; }
    sleep 1
done
curl -sf -X POST "$SEC/verify-email" -H 'Content-Type: application/json' -d "{\"token\":\"$MFA_TOKEN\"}" >/dev/null
MFA_ACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$MFA_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
# reads the newest 6-digit sign-in code mailed to a target (empty on any hiccup, never throws)
read_signin_code() {
    python3 - "$MAIL_UI" "$1" <<'PY'
import json, re, sys, urllib.request
mail_ui, target = sys.argv[1], sys.argv[2]
try:
    search = json.load(urllib.request.urlopen(f"{mail_ui}/api/v1/search?query=to:{target}"))
    for m in search.get("messages", []):
        if m.get("Subject") == "Your sign-in code":
            text = json.load(urllib.request.urlopen(f"{mail_ui}/api/v1/message/{m['ID']}"))["Text"]
            hit = re.search(r"\b(\d{6})\b", text)
            if hit:
                print(hit.group(1))
                break
except Exception:
    pass
PY
}
# wait for a sign-in code for $1 that differs from $2 (the enrolment code and the sign-in code
# share a subject, so we must not grab the stale one that is already in the mailbox)
latest_code() {
    local exclude="${2:-}"
    for i in $(seq 1 30); do
        CODE=$(read_signin_code "$1")
        [ -n "${CODE:-}" ] && [ "$CODE" != "$exclude" ] && { echo "$CODE"; return; }
        sleep 1
    done
}
# enrol is step-up; start sends a code, confirm seals it
elevate "$MFA_ACCESS" enrol-factor
curl -sf -X POST "$SEC/account/factors/EMAIL_CODE/enroll/start" -H "Authorization: Bearer $MFA_ACCESS" \
    -H 'Content-Type: application/json' -d '{}' >/dev/null
ENROL_CODE=$(latest_code "$MFA_MAIL")
[ -n "${ENROL_CODE:-}" ] || { echo "FAIL: no enrolment code mailed"; exit 1; }
ENROLLED=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/factors/EMAIL_CODE/enroll/confirm" \
    -H "Authorization: Bearer $MFA_ACCESS" -H 'Content-Type: application/json' -d "{\"code\":\"$ENROL_CODE\"}")
[ "$ENROLLED" = 200 ] || { echo "FAIL: e-mail factor enrolment ($ENROLLED)"; exit 1; }
# now the password alone yields a ticket, not a session
MFA_RESP=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$MFA_MAIL\",\"password\":\"$PASSWORD\"}")
TICKET=$(echo "$MFA_RESP" | python3 -c 'import json,sys; b=json.load(sys.stdin); print(b["mfaTicket"] if b.get("status")=="MFA_REQUIRED" else "")')
[ -n "$TICKET" ] || { echo "FAIL: password alone did not require MFA ($MFA_RESP)"; exit 1; }
# the sign-in code is the fresh one, not the enrolment code still sitting in the mailbox
SIGNIN_CODE=$(latest_code "$MFA_MAIL" "$ENROL_CODE")
[ -n "${SIGNIN_CODE:-}" ] || { echo "FAIL: no sign-in code mailed"; exit 1; }
MFA_SESSION=$(curl -s -X POST "$SEC/authenticate/factor" -H 'Content-Type: application/json' \
    -d "{\"mfaTicket\":\"$TICKET\",\"proof\":\"$SIGNIN_CODE\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("accessToken",""))')
[ -n "$MFA_SESSION" ] || { echo "FAIL: the mailed code did not complete the sign-in"; exit 1; }
curl -sf "$SEC/me" -H "Authorization: Bearer $MFA_SESSION" | grep -q "$MFA_MAIL" \
    || { echo "FAIL: /me does not know the MFA user after the two-step sign-in"; exit 1; }

step "MFA: TOTP (authenticator app) — enrol with an otpauth secret, sign in with a computed code"
TOTP_MAIL="smoke-totp-$(date +%s)@example.com"
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$TOTP_MAIL\",\"password\":\"$PASSWORD\"}" >/dev/null
for i in $(seq 1 30); do
    MSG=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$TOTP_MAIL" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$MSG" ] && { TT=$(curl -sf "$MAIL_UI/api/v1/message/$MSG" | python3 -c \
        'import json,sys,re; print(re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", json.load(sys.stdin)["Text"]).group(1))'); break; }
    sleep 1
done
curl -sf -X POST "$SEC/verify-email" -H 'Content-Type: application/json' -d "{\"token\":\"$TT\"}" >/dev/null
TOTP_ACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$TOTP_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin)["accessToken"])')
# computes the current TOTP code from a base32 secret (stdlib only)
totp_code() { python3 - "$1" <<'PY'
import base64, hashlib, hmac, struct, sys, time
key = base64.b32decode(sys.argv[1] + "=" * (-len(sys.argv[1]) % 8))
counter = struct.pack(">Q", int(time.time()) // 30)
h = hmac.new(key, counter, hashlib.sha1).digest()
o = h[-1] & 0x0f
print("%06d" % ((struct.unpack(">I", h[o:o+4])[0] & 0x7fffffff) % 1000000))
PY
}
elevate "$TOTP_ACCESS" enrol-factor
OTPAUTH=$(curl -sf -X POST "$SEC/account/factors/TOTP/enroll/start" -H "Authorization: Bearer $TOTP_ACCESS" \
    -H 'Content-Type: application/json' -d '{}' | python3 -c 'import json,sys; print(json.load(sys.stdin).get("display",""))')
SECRET=$(echo "$OTPAUTH" | python3 -c 'import sys,re; print(re.search(r"secret=([A-Z2-7]+)", sys.stdin.read()).group(1))')
[ -n "$SECRET" ] || { echo "FAIL: TOTP enrol returned no secret"; exit 1; }
TOTP_ENROLLED=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/factors/TOTP/enroll/confirm" \
    -H "Authorization: Bearer $TOTP_ACCESS" -H 'Content-Type: application/json' -d "{\"code\":\"$(totp_code "$SECRET")\"}")
[ "$TOTP_ENROLLED" = 200 ] || { echo "FAIL: TOTP enrolment ($TOTP_ENROLLED)"; exit 1; }
# a code is good once: the confirmation spent this 30-second step, so the sign-in waits for the next
next_totp_step() {
    local spent=$(( $(date +%s) / 30 ))
    while [ $(( $(date +%s) / 30 )) -eq "$spent" ]; do sleep 1; done
}
next_totp_step
TOTP_TICKET=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$TOTP_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; b=json.load(sys.stdin); print(b.get("mfaTicket",""))')
[ -n "$TOTP_TICKET" ] || { echo "FAIL: TOTP sign-in did not require the factor"; exit 1; }
TOTP_SESSION=$(curl -s -X POST "$SEC/authenticate/factor" -H 'Content-Type: application/json' \
    -d "{\"mfaTicket\":\"$TOTP_TICKET\",\"proof\":\"$(totp_code "$SECRET")\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("accessToken",""))')
[ -n "$TOTP_SESSION" ] || { echo "FAIL: the TOTP code did not complete the sign-in"; exit 1; }
curl -sf "$SEC/me" -H "Authorization: Bearer $TOTP_SESSION" | grep -q "$TOTP_MAIL" \
    || { echo "FAIL: /me does not know the TOTP user after sign-in"; exit 1; }

step "MFA: a recovery code stands in for the factor once (generated, spent, dead on replay)"
# generating them is step-up, and this account has a factor to re-prove with
RC_STEP_UP=$(curl -sf -X POST "$SEC/account/step-up" -H "Authorization: Bearer $TOTP_SESSION" \
    -H 'Content-Type: application/json' -d "{\"action\":\"generate-recovery-codes\",\"password\":\"$PASSWORD\"}" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin).get("stepUpTicket",""))')
[ -n "$RC_STEP_UP" ] || { echo "FAIL: step-up before recovery codes did not ask for the factor"; exit 1; }
next_totp_step
ELEV=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/step-up/factor" \
    -H "Authorization: Bearer $TOTP_SESSION" -H 'Content-Type: application/json' \
    -d "{\"stepUpTicket\":\"$RC_STEP_UP\",\"proof\":\"$(totp_code "$SECRET")\"}")
[ "$ELEV" = 200 ] || { echo "FAIL: step-up with the TOTP code expected 200, got $ELEV"; exit 1; }
RC_CODES=$(curl -sf -X POST "$SEC/account/recovery-codes" -H "Authorization: Bearer $TOTP_SESSION")
RC_FIRST=$(echo "$RC_CODES" | python3 -c 'import json,sys; print(json.load(sys.stdin)["codes"][0])')
[ -n "$RC_FIRST" ] || { echo "FAIL: no recovery codes generated, got: $RC_CODES"; exit 1; }
RC_TICKET=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$TOTP_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("mfaTicket",""))')
RC_SESSION=$(curl -s -X POST "$SEC/authenticate/factor" -H 'Content-Type: application/json' \
    -d "{\"mfaTicket\":\"$RC_TICKET\",\"proof\":\"$RC_FIRST\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("accessToken",""))')
[ -n "$RC_SESSION" ] || { echo "FAIL: the recovery code did not complete the sign-in"; exit 1; }
RC_LEFT=$(curl -sf "$SEC/account/recovery-codes" -H "Authorization: Bearer $RC_SESSION" | python3 -c 'import json,sys; print(json.load(sys.stdin)["unused"])')
[ "$RC_LEFT" = 9 ] || { echo "FAIL: expected 9 unused recovery codes after spending one, got $RC_LEFT"; exit 1; }
RC_TICKET2=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$TOTP_MAIL\",\"password\":\"$PASSWORD\"}" | python3 -c 'import json,sys; print(json.load(sys.stdin).get("mfaTicket",""))')
RC_REPLAY=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/authenticate/factor" -H 'Content-Type: application/json' \
    -d "{\"mfaTicket\":\"$RC_TICKET2\",\"proof\":\"$RC_FIRST\"}")
[ "$RC_REPLAY" = 401 ] || { echo "FAIL: a spent recovery code should be refused, got $RC_REPLAY"; exit 1; }

step "mail service refuses a caller without the API key"
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$EMAIL_SVC/mails" \
    -H 'Content-Type: application/json' -d '{"to":"x@example.com","subject":"Hi","text":"Hello"}')
[ "$STATUS" = 401 ] || { echo "FAIL: expected 401 without API key, got $STATUS"; exit 1; }

step "meme service: anonymous upload is refused, the security-issued token unlocks it"
TMP_IMG=$(mktemp --suffix=.bmp)
python3 - "$TMP_IMG" <<'EOF'
import os, struct, sys
# minimal valid 2x2 24-bit BMP, no external deps; random pixels so content-hash
# deduplication never links this run's meme to an earlier run's votes
w, h = 2, 2
row = os.urandom(3) * w + b'\x00' * ((4 - (w * 3) % 4) % 4)
pixels = row * h
header = b'BM' + struct.pack('<IHHI', 54 + len(pixels), 0, 0, 54) \
       + struct.pack('<IiiHHIIiiII', 40, w, h, 1, 24, 0, len(pixels), 2835, 2835, 0, 0)
open(sys.argv[1], 'wb').write(header + pixels)
EOF
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -F "file=@$TMP_IMG;type=image/bmp" "$MEMES/memes")
[ "$STATUS" = 401 ] || { echo "FAIL: anonymous upload expected 401, got $STATUS"; exit 1; }
MEME_ID=$(curl -sf -H "Authorization: Bearer $ACCESS" -F "file=@$TMP_IMG;type=image/bmp" "$MEMES/memes" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
rm -f "$TMP_IMG"

step "browsing is public; comment is signed by the security identity"
curl -sf "$MEMES/memes/$MEME_ID" | head -c 4 | grep -q PNG \
    || { echo "FAIL: meme was not served back as PNG"; exit 1; }
curl -sf "$MEMES/memes" | grep -q "$MEME_ID" || { echo "FAIL: meme missing from the public gallery"; exit 1; }

step "the image bytes live in object storage (MinIO), not in the meme row"
docker compose -p security exec -T minio ls "/bitnami/minio/data/memes/$MEME_ID" >/dev/null 2>&1 \
    || { echo "FAIL: meme $MEME_ID has no object in the MinIO bucket"; exit 1; }
COMMENT_ID=$(curl -sf -X POST "$COMMENTS/memes/$MEME_ID/comments" -H "Authorization: Bearer $ACCESS" \
    -H 'Content-Type: application/json' -d '{"text":"smoke says hi"}' | python3 -c \
    'import json,sys; print(json.load(sys.stdin)["id"])')
# a public thread signs with the masked address, never the whole one
THREAD=$(curl -sf "$COMMENTS/memes/$MEME_ID/comments")
echo "$THREAD" | grep -qF "${USER_MAIL:0:1}***@example.com" \
    || { echo "FAIL: comment not signed by the masked $USER_MAIL, got: $THREAD"; exit 1; }
if echo "$THREAD" | grep -qF "$USER_MAIL"; then echo "FAIL: the thread shows the whole address"; exit 1; fi

step "votes are a toggle: up-vote counts, repeating it retracts (memes and comments)"
vote() { curl -sf -X POST "$1" -H "Authorization: Bearer $ACCESS" \
    -H 'Content-Type: application/json' -d '{"direction":"UP"}'; }
R=$(vote "$MEMES/memes/$MEME_ID/votes" | python3 -c 'import json,sys; b=json.load(sys.stdin); print(b["score"], b["myVote"])')
[ "$R" = "1 UP" ] || { echo "FAIL: first up-vote expected '1 UP', got '$R'"; exit 1; }
R=$(vote "$MEMES/memes/$MEME_ID/votes" | python3 -c 'import json,sys; b=json.load(sys.stdin); print(b["score"], b["myVote"])')
[ "$R" = "0 None" ] || { echo "FAIL: repeated up-vote should retract ('0 None'), got '$R'"; exit 1; }
vote "$MEMES/memes/$MEME_ID/votes" >/dev/null   # vote back for the hot check
R=$(vote "$COMMENTS/memes/$MEME_ID/comments/$COMMENT_ID/votes" | python3 -c 'import json,sys; print(json.load(sys.stdin)["score"])')
[ "$R" = 1 ] || { echo "FAIL: comment up-vote expected score 1, got '$R'"; exit 1; }
R=$(vote "$COMMENTS/memes/$MEME_ID/comments/$COMMENT_ID/votes" | python3 -c 'import json,sys; print(json.load(sys.stdin)["score"])')
[ "$R" = 0 ] || { echo "FAIL: repeated comment up-vote should retract (0), got '$R'"; exit 1; }
curl -sf "$MEMES/memes/hot" | grep -q "$MEME_ID" || { echo "FAIL: meme missing from /memes/hot"; exit 1; }

step "account-deletion SAGA: memes, comments and collections purged, account gone"
LEAVER="smoke-leaver-$(date +%s)@example.com"
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$LEAVER\",\"password\":\"$PASSWORD\"}" >/dev/null
LTOKEN=""
for i in $(seq 1 30); do
    MSG=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$LEAVER" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$MSG" ] && { LTOKEN=$(curl -sf "$MAIL_UI/api/v1/message/$MSG" | python3 -c \
        'import json,sys,re; print(re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", json.load(sys.stdin)["Text"]).group(1))'); break; }
    sleep 1
done
curl -sf -X POST "$SEC/verify-email" -H 'Content-Type: application/json' -d "{\"token\":\"$LTOKEN\"}" >/dev/null
LACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$LEAVER\",\"password\":\"$PASSWORD\"}" | python3 -c \
    'import json,sys; print(json.load(sys.stdin)["accessToken"])')
# the leaver comments on someone else's meme and uploads their own; both go away
curl -sf -X POST "$COMMENTS/memes/$MEME_ID/comments" -H "Authorization: Bearer $LACCESS" \
    -H 'Content-Type: application/json' -d '{"text":"Lorem ipsum"}' >/dev/null
TMP2=$(mktemp --suffix=.bmp)
python3 - "$TMP2" <<'EOF'
import os, struct, sys
w, h = 2, 2
row = os.urandom(3) * w + b'\x00' * ((4 - (w * 3) % 4) % 4)
pixels = row * h
header = b'BM' + struct.pack('<IHHI', 54 + len(pixels), 0, 0, 54) \
       + struct.pack('<IiiHHIIiiII', 40, w, h, 1, 24, 0, len(pixels), 2835, 2835, 0, 0)
open(sys.argv[1], 'wb').write(header + pixels)
EOF
LEAVER_MEME=$(curl -sf -H "Authorization: Bearer $LACCESS" -F "file=@$TMP2;type=image/bmp" "$MEMES/memes" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
rm -f "$TMP2"
# the leaver saves a favourite in user-collections — the saga's third axis must clear it too
curl -sf -X PUT "$COLLECTIONS/collections/favourites/items/meme/$MEME_ID" -H "Authorization: Bearer $LACCESS" >/dev/null
SAVED=$(curl -sf "$COLLECTIONS/collections/favourites/items" -H "Authorization: Bearer $LACCESS" \
    | python3 -c 'import json,sys; print(len(json.load(sys.stdin)))')
[ "$SAVED" = 1 ] || { echo "FAIL: expected 1 saved favourite before deletion, got $SAVED"; exit 1; }
# deleting is step-up (FULL_CHAIN): no factors here, so re-entering the password elevates at once
ELEV=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/step-up" -H "Authorization: Bearer $LACCESS" \
    -H 'Content-Type: application/json' -d "{\"action\":\"delete-account\",\"password\":\"$PASSWORD\"}")
[ "$ELEV" = 200 ] || { echo "FAIL: step-up before deletion expected 200, got $ELEV"; exit 1; }
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$SEC/account/$LEAVER" -H "Authorization: Bearer $LACCESS")
[ "$STATUS" = 202 ] || { echo "FAIL: deletion request expected 202, got $STATUS"; exit 1; }
STATUS=""
for i in 1 2 3; do   # the lock is synchronous, but under load give the request a moment to be seen
    STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/authenticate" \
        -H 'Content-Type: application/json' -d "{\"email\":\"$LEAVER\",\"password\":\"$PASSWORD\"}")
    [ "$STATUS" = 401 ] && break
    sleep 1
done
[ "$STATUS" = 401 ] || { echo "FAIL: locked account expected 401, got $STATUS"; exit 1; }
SAGA_OK=""
for i in $(seq 1 30); do
    MEME_GONE=$(curl -s -o /dev/null -w '%{http_code}' "$MEMES/memes/$LEAVER_MEME")
    COMMENT_GONE=$(curl -sf "$COMMENTS/memes/$MEME_ID/comments" | python3 -c \
        'import json,sys; cs=json.load(sys.stdin); print(not any(c["text"]=="Lorem ipsum" for c in cs))')
    # the token still verifies offline (until exp), so we can read the now-empty collection
    COLL_GONE=$(curl -sf "$COLLECTIONS/collections/favourites/items" -H "Authorization: Bearer $LACCESS" \
        | python3 -c 'import json,sys; print(len(json.load(sys.stdin)) == 0)')
    if [ "$MEME_GONE" = 404 ] && [ "$COMMENT_GONE" = True ] && [ "$COLL_GONE" = True ]; then SAGA_OK=yes; break; fi
    sleep 2
done
[ -n "$SAGA_OK" ] || { echo "FAIL: purge incomplete (meme:$MEME_GONE comment gone:$COMMENT_GONE collection gone:$COLL_GONE)"; exit 1; }
# register answers 201 whether the email is taken or not (anti-enumeration), so a status probe
# can no longer detect the freed email. The goodbye mail is sent in the same transaction that
# deletes the user row, so once it shows up the email IS free — prove it by re-registering and
# expecting a SECOND verification mail (a still-taken address would mail an
# "already have an account" notice instead).
GOODBYE=""
for i in $(seq 1 30); do   # the goodbye mail is async (Kafka -> email -> SMTP); give it a moment
    curl -sf "$MAIL_UI/api/v1/search?query=to:$LEAVER" | grep -q "account is deleted" && { GOODBYE=1; break; }
    sleep 2
done
[ -n "$GOODBYE" ] || { echo "FAIL: no goodbye mail"; exit 1; }
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$LEAVER\",\"password\":\"$PASSWORD\"}" >/dev/null
VERIFY_MAILS=""
for i in $(seq 1 15); do
    VERIFY_MAILS=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$LEAVER" | python3 -c \
        'import json,sys; ms=json.load(sys.stdin)["messages"]; print(sum(1 for m in ms if m["Subject"]=="Verify your email"))')
    [ "$VERIFY_MAILS" -ge 2 ] && break
    sleep 2
done
[ "$VERIFY_MAILS" -ge 2 ] || { echo "FAIL: email not freed after full saga (verification mails: $VERIFY_MAILS)"; exit 1; }

step "an ADMIN closes an account keeping what the community voted up; comments go"
KEEPER="smoke-keeper-$(date +%s)@example.com"
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$KEEPER\",\"password\":\"$PASSWORD\"}" >/dev/null
KTOKEN=""
for i in $(seq 1 30); do
    MSG=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$KEEPER" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$MSG" ] && { KTOKEN=$(curl -sf "$MAIL_UI/api/v1/message/$MSG" | python3 -c \
        'import json,sys,re; print(re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", json.load(sys.stdin)["Text"]).group(1))'); break; }
    sleep 1
done
curl -sf -X POST "$SEC/verify-email" -H 'Content-Type: application/json' -d "{\"token\":\"$KTOKEN\"}" >/dev/null
KACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$KEEPER\",\"password\":\"$PASSWORD\"}" | python3 -c \
    'import json,sys; print(json.load(sys.stdin)["accessToken"])')
TMP3=$(mktemp --suffix=.bmp)
python3 - "$TMP3" <<'EOF'
import os, struct, sys
w, h = 2, 2
row = os.urandom(3) * w + b'\x00' * ((4 - (w * 3) % 4) % 4)
pixels = row * h
header = b'BM' + struct.pack('<IHHI', 54 + len(pixels), 0, 0, 54) \
       + struct.pack('<IiiHHIIiiII', 40, w, h, 1, 24, 0, len(pixels), 2835, 2835, 0, 0)
open(sys.argv[1], 'wb').write(header + pixels)
EOF
KEEPER_MEME=$(curl -sf -H "Authorization: Bearer $KACCESS" -F "file=@$TMP3;type=image/bmp" "$MEMES/memes" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
rm -f "$TMP3"
curl -sf -X POST "$MEMES/memes/$KEEPER_MEME/votes" -H "Authorization: Bearer $ACCESS" \
    -H 'Content-Type: application/json' -d '{"direction":"UP"}' >/dev/null   # the community likes it
curl -sf -X POST "$COMMENTS/memes/$MEME_ID/comments" -H "Authorization: Bearer $KACCESS" \
    -H 'Content-Type: application/json' -d '{"text":"chosen to vanish"}' >/dev/null
# The conditions are an ADMIN's to state — the leaver's own route takes no body and destroys
# everything, so this scenario is driven from the admin door. admin@example.com is the dev stack's
# bootstrap admin (SECURITY_BOOTSTRAP_ADMINS), registered and verified like anybody else.
ADMIN_EMAIL="admin@example.com"
curl -s -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$ADMIN_EMAIL\",\"password\":\"$PASSWORD\"}" >/dev/null
ATOKEN=""
for i in $(seq 1 30); do
    MSG=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$ADMIN_EMAIL" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$MSG" ] && { ATOKEN=$(curl -sf "$MAIL_UI/api/v1/message/$MSG" | python3 -c \
        'import json,sys,re; t=re.search(r"(?:token|verify)=([A-Za-z0-9_\-]+)", json.load(sys.stdin)["Text"]); print(t.group(1) if t else "")'); break; }
    sleep 1
done
[ -n "$ATOKEN" ] && curl -s -X POST "$SEC/verify-email" -H 'Content-Type: application/json' \
    -d "{\"token\":\"$ATOKEN\"}" >/dev/null
AACCESS=$(curl -sf -X POST "$SEC/authenticate" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$ADMIN_EMAIL\",\"password\":\"$PASSWORD\"}" | python3 -c \
    'import json,sys; print(json.load(sys.stdin)["accessToken"])')
[ -n "$AACCESS" ] || { echo "FAIL: could not sign the bootstrap admin in"; exit 1; }
ELEV=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$SEC/account/step-up" \
    -H "Authorization: Bearer $AACCESS" -H 'Content-Type: application/json' \
    -d "{\"action\":\"admin-delete-account\",\"password\":\"$PASSWORD\"}")
[ "$ELEV" = 200 ] || { echo "FAIL: admin step-up before closing an account expected 200, got $ELEV"; exit 1; }
STATUS=$(curl -s -o /dev/null -w '%{http_code}' -X DELETE "$SEC/account/$KEEPER" \
    -H "Authorization: Bearer $AACCESS" -H 'Content-Type: application/json' \
    -d '{"purge":{"memes":"KEEP_POPULAR_ANONYMIZED:1","comments":"DELETE"}}')
[ "$STATUS" = 202 ] || { echo "FAIL: admin account closure expected 202, got $STATUS"; exit 1; }
WIZ_OK=""
for i in $(seq 1 30); do
    KEPT=$(curl -s -o /dev/null -w '%{http_code}' "$MEMES/memes/$KEEPER_MEME")
    GONE=$(curl -sf "$COMMENTS/memes/$MEME_ID/comments" | python3 -c \
        'import json,sys; print(any(c["text"]=="chosen to vanish" for c in json.load(sys.stdin)))')
    if [ "$KEPT" = 200 ] && [ "$GONE" = False ]; then WIZ_OK=yes; break; fi
    sleep 2
done
[ -n "$WIZ_OK" ] || { echo "FAIL: the admin's purge rule was not honoured (kept:$KEPT commentGone:$GONE)"; exit 1; }
# same freed-email proof as above: goodbye mail first, then a re-register must start a
# brand-new verification (register alone is 201 either way — anti-enumeration)
GOODBYE2=""
for i in $(seq 1 30); do
    curl -sf "$MAIL_UI/api/v1/search?query=to:$KEEPER" | grep -q "account is deleted" && { GOODBYE2=1; break; }
    sleep 2
done
[ -n "$GOODBYE2" ] || { echo "FAIL: no goodbye mail after the admin-closed saga"; exit 1; }
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$KEEPER\",\"password\":\"$PASSWORD\"}" >/dev/null
VERIFY_MAILS=""
for i in $(seq 1 15); do
    VERIFY_MAILS=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$KEEPER" | python3 -c \
        'import json,sys; ms=json.load(sys.stdin)["messages"]; print(sum(1 for m in ms if m["Subject"]=="Verify your email"))')
    [ "$VERIFY_MAILS" -ge 2 ] && break
    sleep 2
done
[ "$VERIFY_MAILS" -ge 2 ] || { echo "FAIL: email not freed after the admin-closed saga (verification mails: $VERIFY_MAILS)"; exit 1; }

step "resilience: a mail requested while the mail service is DOWN arrives once it is back"
RESIL_MAIL="smoke-resil-$(date +%s)@example.com"
docker compose -p security stop email >/dev/null 2>&1
curl -sf -X POST "$SEC/register" -H 'Content-Type: application/json' \
    -d "{\"email\":\"$RESIL_MAIL\",\"password\":\"$PASSWORD\"}" >/dev/null \
    || { echo "FAIL: registration must survive a mail-service outage"; docker compose -p security start email >/dev/null; exit 1; }
docker compose -p security start email >/dev/null 2>&1
FOUND=""
for i in $(seq 1 45); do
    FOUND=$(curl -sf "$MAIL_UI/api/v1/search?query=to:$RESIL_MAIL" | python3 -c \
        'import json,sys; m=json.load(sys.stdin)["messages"]; print(m[0]["ID"] if m else "")')
    [ -n "$FOUND" ] && break
    sleep 2
done
[ -n "$FOUND" ] || { echo "FAIL: outbox event did not reach the mail service after restart"; exit 1; }

step "one address: the page and every service behind it answer on the portal's port"
PORTAL=http://localhost:8000
curl -sf "$PORTAL/" | grep -q '<div id="root">' \
    || { echo "FAIL: portal-ui is not serving its page"; exit 1; }
for probe in "200 memes/hot" "200 memes/warmup/comments" "200 oauth/providers" \
             "401 collections/favourites/items" "404 metrics"; do
    read -r EXPECTED ROUTE <<<"$probe"
    GOT=$(curl -s -o /dev/null -w '%{http_code}' "$PORTAL/api/$ROUTE")
    [ "$GOT" = "$EXPECTED" ] || { echo "FAIL: $PORTAL/api/$ROUTE answered $GOT, expected $EXPECTED"; exit 1; }
done

if [ -n "$WITH_OBSERVABILITY" ]; then
step "observability: Prometheus scrapes containers, Grafana serves the dashboard"
for i in $(seq 1 30); do
    UP=$(curl -sf "http://localhost:9090/api/v1/query?query=up%7Bjob%3D%22cadvisor%22%7D" \
        | python3 -c 'import json,sys; r=json.load(sys.stdin)["data"]["result"]; print(r[0]["value"][1] if r else "0")' 2>/dev/null || echo 0)
    [ "$UP" = 1 ] && break
    [ "$i" = 30 ] && { echo "FAIL: Prometheus never saw cAdvisor up"; exit 1; }
    sleep 2
done
curl -sf http://localhost:3000/api/health | grep -q '"database": *"ok"' \
    || { echo "FAIL: Grafana health not ok"; exit 1; }
curl -sf "http://localhost:3000/api/dashboards/uid/stack-containers" >/dev/null \
    || { echo "FAIL: the provisioned dashboard is missing"; exit 1; }
TRACED=""
for i in $(seq 1 30); do
    TRACED=$(curl -s "http://localhost:3000/api/datasources/proxy/uid/tempo/api/search/tag/service.name/values")
    echo "$TRACED" | grep -q security && break
    [ "$i" = 30 ] && { echo "FAIL: no traces from security in Tempo, got: $TRACED"; exit 1; }
    sleep 2
done
fi

if [ -n "$WITH_FORMULA" ]; then
step "formula: the Python race module simulates, the backend streams state over SSE"
FORMULA=http://localhost:8084
for i in $(seq 1 30); do curl -sf "$FORMULA/drivers" >/dev/null && break; sleep 2; done
DRIVERS=$(curl -sf "$FORMULA/drivers" | python3 -c 'import json,sys; print(len(json.load(sys.stdin)))')
if [ "$DRIVERS" -lt 2 ]; then
    curl -sf -X POST "$FORMULA/drivers" -H 'Content-Type: application/json' \
        -d '{"name":"SmokeAce","pace":95,"aggression":40,"consistency":92}' >/dev/null
    curl -sf -X POST "$FORMULA/drivers" -H 'Content-Type: application/json' \
        -d '{"name":"SmokeRival","pace":90,"aggression":85,"consistency":60}' >/dev/null
fi
step "formula gates game actions behind a security token (anon start refused)"
ANON=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$FORMULA/broadcast/races" \
    -H 'Content-Type: application/json' -d '{"laps":5}')
[ "$ANON" = 401 ] || { echo "FAIL: anonymous race start expected 401, got $ANON"; exit 1; }
RACE=$(curl -sf -X POST "$FORMULA/broadcast/races" -H "Authorization: Bearer $ACCESS" \
    -H 'Content-Type: application/json' -d '{"laps":5}' \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["raceId"])')
STREAM=$(curl -sN --max-time 20 "$FORMULA/broadcast/races/$RACE/stream")
echo "$STREAM" | grep -q "event: frame"  || { echo "FAIL: no frames on the race stream"; exit 1; }
echo "$STREAM" | grep -q "event: result" || { echo "FAIL: race stream did not finish with a result"; exit 1; }

step "formula A4: the sim's port is NOT on the host (engine code never faces the network)"
if curl -s --max-time 3 http://localhost:8090/calendar >/dev/null 2>&1; then
    echo "FAIL: race-sim answers on the host — the engine must live on the internal network only"
    exit 1
fi

step "formula A4: bot upload -> exam -> licence flows through the JWT-gated game instead"
BOT_DRIVER=$(curl -sf -X POST "$FORMULA/broadcast/team/drivers" -H "Authorization: Bearer $ACCESS" \
    -H 'Content-Type: application/json' \
    -d '{"name":"SmokeBotSeat","pace":88,"aggression":60,"consistency":85}' \
    | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
UPLOAD=$(python3 - "$BOT_DRIVER" <<'PY'
import json, sys
code = open("../formula/formula-simulator/bots/example-bot.py").read()
print(json.dumps({"filename": "smoke-example-bot.py", "code": code}))
PY
)
CARD=$(curl -sf --max-time 930 -X POST "$FORMULA/broadcast/team/drivers/$BOT_DRIVER/bot/upload" \
    -H "Authorization: Bearer $ACCESS" -H 'Content-Type: application/json' -d "$UPLOAD")
echo "$CARD" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d.get("grade"), d' \
    || { echo "FAIL: bot upload did not come back with an exam grade"; exit 1; }
fi

echo
echo "SMOKE PASS: register -> mail(Mailpit via Kafka) -> verify -> sign-in -> /me, mail auth,"
echo "            social login via the stub IdP (OAuth code+PKCE -> session -> /me),"
echo "            social login, USERINFO flavour (github-shaped: access token -> /userinfo -> session),"
echo "            MFA: enrol e-mail factor, password -> ticket -> mailed code -> session,"
echo "            MFA: enrol TOTP (authenticator app), password -> ticket -> computed code -> session,"
echo "            MFA: recovery code stands in for the factor once (batch shown once; replay refused),"
echo "            memes gated by security (401 anon; public reads; toggle votes on memes and comments),"
echo "            outbox survives a mail-service outage,"
echo "            delete-account SAGA: memes, comments and collections purged, goodbye mail, email freed,"
echo "            wizard override honoured: popular meme kept anonymised, chosen comments deleted,"
echo "            the portal on one address: the page and every service behind it"
if [ -n "$WITH_OBSERVABILITY" ]; then
    echo "            observability: Prometheus scrapes cAdvisor, Grafana has its dashboard, Tempo has the traces"
else
    echo "NOT CHECKED: observability (--observability)"
fi
if [ -n "$WITH_FORMULA" ]; then
    echo "            formula race simulated in Python and streamed as SSE state"
fi
