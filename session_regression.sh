#!/usr/bin/env bash
# session_regression.sh — curl-driven regression coverage for the
# session-backed endpoints: /api/login, /api/user/password,
# /api/me/customers/{id}/orders (inStock), /api/me/orders/{id}/ship
# with ?balanceAsNewOrder=true, /api/me/items/{id}/receive + the
# Restocked email crossing check.
#
# Assumes the restdemo WAR is already deployed. The CRUD endpoints under
# /api/inventory, /api/customer, /api/orders stay BASIC-authed and are
# not exercised here; they belong in a separate inventory_regression.sh.
#
# Exits non-zero if any check fails. Prints one line per check:
#   PASS <status> <description>
#   FAIL <status> <description>        curl: <reproducer>
#
# Env:
#   BASE      default http://hal9000:8080/restdemo
#   SESSION_USER  session username (default Steve). Named this way to
#                 avoid clashing with the shell's built-in $USER.
#   PASS      session password (default Chicag0) — pre-change
#   NEW_PASS  temporary password used by the change-password checks
#             (default sess-regression-pw-1). Rotated back to $PASS.
#   AUTH      BASIC creds for inventory writes (needed to make the
#             shipped inventory items exist). Default alice:alice-pw-1.
#   LOGFILE   GlassFish server.log path for the Restocked email crossing
#             check. Default /usr/local/glassfish8/glassfish/domains/domain1/logs/server.log.
#             When unreadable (remote run), log-dependent checks SKIP.
#
# Requires: curl, jq, bash 4+.

set -u -o pipefail

BASE="${BASE:-http://hal9000:8080/restdemo}"
SESSION_USER="${SESSION_USER:-Steve}"
PASS="${PASS:-Chicag0}"
NEW_PASS="${NEW_PASS:-sess-regression-pw-1}"
AUTH="${AUTH:-alice:alice-pw-1}"

CK=$(mktemp)
MOLLY_CK=$(mktemp)
trap 'rm -f "$CK" "$MOLLY_CK"' EXIT

pass=0; fail=0

check() {
    local desc="$1" expected_status="$2" status="$3" body="$4" repro="$5"
    if [[ "$status" == "$expected_status" ]]; then
        pass=$((pass+1))
        printf 'PASS %s %s\n' "$status" "$desc"
    else
        fail=$((fail+1))
        printf 'FAIL want=%s got=%s %s\n    curl: %s\n    body: %s\n' \
            "$expected_status" "$status" "$desc" "$repro" "$body"
    fi
}

check_json_message() {
    local desc="$1" expected_msg="$2" body="$3" repro="$4"
    local got
    got=$(printf '%s' "$body" | jq -r '.message // empty' 2>/dev/null)
    if [[ "$got" == "$expected_msg" ]]; then
        pass=$((pass+1))
        printf 'PASS msg %s\n' "$desc"
    else
        fail=$((fail+1))
        printf 'FAIL msg %s\n    want=%q\n    got=%q\n    curl: %s\n' \
            "$desc" "$expected_msg" "$got" "$repro"
    fi
}

echo "=== Session tests ==="

login() {
    local u="$1" p="$2"
    rm -f "$CK"
    curl -s -o /dev/null -w '%{http_code}' -c "$CK" -X POST \
         --data-urlencode "username=$u" --data-urlencode "password=$p" \
         "$BASE/api/login"
}

# --- /api/login ---------------------------------------------------------

st=$(login "$SESSION_USER" "$PASS")
check "login with known password" 200 "$st" "" \
    "curl -c $CK -X POST --data-urlencode 'username=$SESSION_USER' --data-urlencode 'password=$PASS' $BASE/api/login"

st=$(login "$SESSION_USER" "nope-wrong")
check "login rejects wrong password" 401 "$st" "" \
    "curl -X POST --data-urlencode 'username=$SESSION_USER' --data-urlencode 'password=nope-wrong' $BASE/api/login"

st=$(login "" "")
check "login 400 on blank credentials" 400 "$st" "" \
    "curl -X POST --data-urlencode 'username=' --data-urlencode 'password=' $BASE/api/login"

# re-establish session cookie for the rest of the suite
login "$SESSION_USER" "$PASS" >/dev/null

# --- /api/user/password ---------------------------------------------------

req_pw() {
    local qs="$1"
    curl -s -w $'\n%{http_code}' -b "$CK" -X POST \
         --data-urlencode "currentPassword=${2-}" \
         --data-urlencode "newPassword=${3-}" \
         "$BASE/api/user/password"
}

resp=$(req_pw "" "$PASS" "$NEW_PASS")
body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
check "/api/user/password 200 on happy path" 200 "$st" "$body" \
    "curl -b $CK -X POST --data-urlencode currentPassword=... --data-urlencode newPassword=... $BASE/api/user/password"
check_json_message "happy-path returns 'password updated'" "password updated" "$body" "see above"

# After change, the old password can't log in and the new one can.
st=$(login "$SESSION_USER" "$PASS")
check "old password rejected after change" 401 "$st" "" "curl ... $PASS"

st=$(login "$SESSION_USER" "$NEW_PASS")
check "new password accepted" 200 "$st" "" "curl ... $NEW_PASS"

# wrong current
resp=$(req_pw "" "wrong-current" "something-new")
body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
check "/api/user/password 401 when current is wrong" 401 "$st" "$body" "curl ... wrong-current"
check_json_message "wrong-current returns 'current password is incorrect'" \
    "current password is incorrect" "$body" "see above"

# same new as current
resp=$(req_pw "" "$NEW_PASS" "$NEW_PASS")
body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
check "/api/user/password 400 when new equals current" 400 "$st" "$body" "curl ... same as current"
check_json_message "same-as-current returns differ message" \
    "newPassword must differ from currentPassword" "$body" "see above"

# blank current
resp=$(req_pw "" "" "$NEW_PASS")
body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
check "/api/user/password 400 when current blank" 400 "$st" "$body" "curl ... current blank"
check_json_message "blank-current returns 'currentPassword required'" \
    "currentPassword required" "$body" "see above"

# blank new
resp=$(req_pw "" "$NEW_PASS" "")
body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
check "/api/user/password 400 when new blank" 400 "$st" "$body" "curl ... new blank"
check_json_message "blank-new returns 'newPassword required'" \
    "newPassword required" "$body" "see above"

# unauth
st=$(curl -s -o /dev/null -w '%{http_code}' -X POST \
         --data-urlencode "currentPassword=$NEW_PASS" --data-urlencode "newPassword=whatever" \
         "$BASE/api/user/password")
check "/api/user/password 401 without session" 401 "$st" "" \
    "curl -X POST --data-urlencode ... $BASE/api/user/password"

# Roll the password back for subsequent runs / shared sessions.
req_pw "" "$NEW_PASS" "$PASS" >/dev/null
login "$SESSION_USER" "$PASS" >/dev/null

# --- /api/me/customers/{id}/orders — inStock field ---------------------

CID=$(curl -s -b "$CK" "$BASE/api/me/customers" | jq '.[0].customerId // empty')
if [[ -n "$CID" ]]; then
    body=$(curl -s -b "$CK" "$BASE/api/me/customers/$CID/orders")
    has_field=$(printf '%s' "$body" | jq 'if length == 0 then "empty" else (.[0] | has("inStock")) end')
    if [[ "$has_field" == "true" ]]; then
        pass=$((pass+1))
        printf 'PASS field MyOrder.inStock present on customer %s\n' "$CID"
    elif [[ "$has_field" == "empty" ]]; then
        printf 'SKIP field MyOrder.inStock — customer %s has no orders\n' "$CID"
    else
        fail=$((fail+1))
        printf 'FAIL field MyOrder.inStock missing on customer %s\n    curl: %s\n' \
            "$CID" "curl -b $CK $BASE/api/me/customers/$CID/orders"
    fi
else
    printf 'SKIP /api/me/customers — no customers for %s\n' "$SESSION_USER"
fi

# --- /api/me/orders/{id}/ship?balanceAsNewOrder=true -------------------

# Need an item with stock >= 1 that we can over-order. Pick the highest-
# stock item so balance always lands on a new order row.
item_json=$(curl -s -b "$CK" "$BASE/api/me/items" | jq '[.[] | select(.quantity >= 1)] | max_by(.quantity)')
if [[ -z "$item_json" || "$item_json" == "null" || -z "$CID" ]]; then
    printf 'SKIP ship-split — no items in stock or no customer\n'
else
    ITEM_ID=$(printf '%s' "$item_json" | jq '.itemId')
    STOCK=$(printf '%s' "$item_json" | jq '.quantity')
    OVER=$((STOCK + 3))

    created=$(curl -s -b "$CK" -X POST \
        -d "itemId=$ITEM_ID&quantity=$OVER" \
        "$BASE/api/me/customers/$CID/orders")
    OID=$(printf '%s' "$created" | jq -r '.message // ""' \
        | sed -E 's/.*Order ([0-9]+).*/\1/')

    if [[ -z "$OID" || ! "$OID" =~ ^[0-9]+$ ]]; then
        fail=$((fail+1))
        printf 'FAIL could not create oversized order (resp=%s)\n' "$created"
    else
        resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X POST \
            "$BASE/api/me/orders/$OID/ship?shipQuantity=$STOCK&balanceAsNewOrder=true")
        body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
        check "ship with balanceAsNewOrder=true returns 200" 200 "$st" "$body" \
            "curl -b $CK -X POST $BASE/api/me/orders/$OID/ship?shipQuantity=$STOCK&balanceAsNewOrder=true"

        msg=$(printf '%s' "$body" | jq -r '.message // empty')
        if [[ "$msg" == *"balance of 3 queued as order "* ]]; then
            pass=$((pass+1))
            printf 'PASS msg ship-split message mentions balance queue (%s)\n' "$msg"
        else
            fail=$((fail+1))
            printf 'FAIL msg ship-split message does not mention balance queue\n    got: %s\n' "$msg"
        fi

        # Confirm both rows: original shipped at STOCK, balance order of 3 pending.
        orders=$(curl -s -b "$CK" "$BASE/api/me/customers/$CID/orders")
        orig=$(printf '%s' "$orders" | jq --argjson id "$OID" \
            '[.[] | select(.orderId == $id)][0]')
        bal_id=$(printf '%s' "$msg" | sed -E 's/.*queued as order ([0-9]+).*/\1/')
        bal=$(printf '%s' "$orders" | jq --argjson id "$bal_id" \
            '[.[] | select(.orderId == $id)][0]')

        if [[ $(printf '%s' "$orig" | jq '.quantity')     == "$STOCK" \
           && $(printf '%s' "$orig" | jq '.dateShipped')  != "null"    \
           && $(printf '%s' "$orig" | jq '.cancelled')    == "false" ]]; then
            pass=$((pass+1))
            printf 'PASS db  original order %s rewritten to shipped qty=%s\n' "$OID" "$STOCK"
        else
            fail=$((fail+1))
            printf 'FAIL db  original order %s wrong after split: %s\n' "$OID" "$orig"
        fi

        if [[ $(printf '%s' "$bal" | jq '.quantity')     == 3           \
           && $(printf '%s' "$bal" | jq '.dateShipped')  == "null"      \
           && $(printf '%s' "$bal" | jq '.cancelled')    == "false"     \
           && $(printf '%s' "$bal" | jq '.itemId')       == "$ITEM_ID" ]]; then
            pass=$((pass+1))
            printf 'PASS db  balance order %s created pending qty=3\n' "$bal_id"
        else
            fail=$((fail+1))
            printf 'FAIL db  balance order %s wrong after split: %s\n' "$bal_id" "$bal"
        fi

        # Clean up: cancel the balance order so repeated runs don't pile up.
        curl -s -b "$CK" -X POST "$BASE/api/me/orders/$bal_id/cancel" >/dev/null
    fi
fi

# --- /api/me/items pagination + X-Total-Count --------------------------

hdr_body=$(curl -s -D - -b "$CK" "$BASE/api/me/items?limit=20&offset=0")
total=$(printf '%s' "$hdr_body" | awk 'BEGIN{IGNORECASE=1} /^X-Total-Count:/ {gsub(/\r/, ""); print $2; exit}')
body=$(printf '%s' "$hdr_body" | awk 'f; /^\r?$/ {f=1}')
page_len=$(printf '%s' "$body" | jq 'length')
if [[ -n "$total" && "$page_len" -le 20 ]]; then
    pass=$((pass+1))
    printf 'PASS page /api/me/items limit=20 returns %s rows (X-Total-Count=%s)\n' "$page_len" "$total"
else
    fail=$((fail+1))
    printf 'FAIL page /api/me/items limit=20 — got %s rows, X-Total-Count=%s\n' "$page_len" "$total"
fi

# second page must not overlap the first when offset=20
first=$(curl -s -b "$CK" "$BASE/api/me/items?limit=20&offset=0" | jq '[.[].itemId]')
second=$(curl -s -b "$CK" "$BASE/api/me/items?limit=20&offset=20" | jq '[.[].itemId]')
overlap=$(jq -n --argjson a "$first" --argjson b "$second" '[$a[] | select(. as $x | $b | index($x))] | length')
if [[ "$overlap" -eq 0 ]]; then
    pass=$((pass+1))
    printf 'PASS page offset=0 and offset=20 pages do not overlap\n'
else
    fail=$((fail+1))
    printf 'FAIL page offset pages overlap by %s ids\n' "$overlap"
fi

# bounds
st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" "$BASE/api/me/items?limit=0")
check "/api/me/items 400 on limit=0" 400 "$st" "" "curl -b $CK $BASE/api/me/items?limit=0"
st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" "$BASE/api/me/items?limit=1001")
check "/api/me/items 400 on limit>1000" 400 "$st" "" "curl -b $CK $BASE/api/me/items?limit=1001"
st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" "$BASE/api/me/items?offset=-1")
check "/api/me/items 400 on negative offset" 400 "$st" "" "curl -b $CK $BASE/api/me/items?offset=-1"

# --- /api/me/items/{id}/quantity ---------------------------------------

sample=$(curl -s -b "$CK" "$BASE/api/me/items?limit=1" | jq '.[0]')
if [[ -z "$sample" || "$sample" == "null" ]]; then
    printf 'SKIP update-quantity — no items in inventory\n'
else
    IID=$(printf '%s' "$sample" | jq '.itemId')
    ORIG=$(printf '%s' "$sample" | jq '.quantity')
    NEW_QTY=$((ORIG + 7))

    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        --data-urlencode "quantity=$NEW_QTY" \
        "$BASE/api/me/items/$IID/quantity")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/me/items/$IID/quantity returns 200" 200 "$st" "$body" \
        "curl -b $CK -X PUT -d quantity=$NEW_QTY $BASE/api/me/items/$IID/quantity"

    confirmed=$(curl -s -b "$CK" "$BASE/api/me/items?limit=1000" \
        | jq --argjson id "$IID" '[.[] | select(.itemId == $id)][0].quantity')
    if [[ "$confirmed" == "$NEW_QTY" ]]; then
        pass=$((pass+1))
        printf 'PASS db  inventory item %s now reads quantity=%s\n' "$IID" "$NEW_QTY"
    else
        fail=$((fail+1))
        printf 'FAIL db  inventory item %s reads %s, expected %s\n' "$IID" "$confirmed" "$NEW_QTY"
    fi

    # Roll back so repeated runs don't drift the inventory.
    curl -s -b "$CK" -X PUT --data-urlencode "quantity=$ORIG" \
        "$BASE/api/me/items/$IID/quantity" >/dev/null

    # negative qty
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        --data-urlencode "quantity=-1" "$BASE/api/me/items/$IID/quantity")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/me/items/$IID/quantity 400 on negative qty" 400 "$st" "$body" "curl ... quantity=-1"

    # unknown item id
    st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" -X PUT \
        --data-urlencode "quantity=5" "$BASE/api/me/items/999999999/quantity")
    check "PUT /api/me/items/999999999/quantity 404 on unknown item" 404 "$st" "" \
        "curl -b $CK -X PUT -d quantity=5 $BASE/api/me/items/999999999/quantity"
fi

# --- /api/me/items/{id}/receive + Restocked email --------------------------

LOG="${LOGFILE:-/usr/local/glassfish8/glassfish/domains/domain1/logs/server.log}"
log_readable=0
[[ -r "$LOG" ]] && log_readable=1

RECV_IID=$(curl -s -b "$CK" "$BASE/api/me/items?limit=1000" \
    | jq '[.[] | select(.reorderAt > 0)][0].itemId // empty')
if [[ -z "$RECV_IID" || "$RECV_IID" == "null" ]]; then
    printf 'SKIP /receive — no item with reorderAt > 0 available\n'
else
    sample=$(curl -s -b "$CK" "$BASE/api/me/items?limit=1000" \
        | jq --argjson id "$RECV_IID" '[.[] | select(.itemId == $id)][0]')
    RECV_ORIG_QTY=$(printf '%s' "$sample" | jq '.quantity')
    RECV_PRODUCT=$(printf '%s' "$sample" | jq -r '.product')
    RECV_RA=$(printf '%s' "$sample" | jq '.reorderAt')

    # Validation
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X POST \
        --data-urlencode "delta=0" "$BASE/api/me/items/$RECV_IID/receive")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "POST /api/me/items/$RECV_IID/receive 400 on delta=0" 400 "$st" "$body" \
        "curl -b $CK -X POST -d delta=0 $BASE/api/me/items/$RECV_IID/receive"
    check_json_message "receive 400 on delta=0 returns 'delta must be >= 1'" \
        "delta must be >= 1" "$body" "see above"

    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X POST \
        --data-urlencode "delta=-1" "$BASE/api/me/items/$RECV_IID/receive")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "POST /api/me/items/$RECV_IID/receive 400 on delta=-1" 400 "$st" "$body" \
        "curl -b $CK -X POST -d delta=-1 $BASE/api/me/items/$RECV_IID/receive"

    st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" -X POST \
        --data-urlencode "delta=5" "$BASE/api/me/items/9999999999/receive")
    check "POST /api/me/items/9999999999/receive 404 on unknown item" 404 "$st" "" \
        "curl -b $CK -X POST -d delta=5 $BASE/api/me/items/9999999999/receive"

    # Prime stock to the threshold so a positive delta crosses upward.
    curl -s -b "$CK" -X PUT --data-urlencode "quantity=$RECV_RA" \
        "$BASE/api/me/items/$RECV_IID/quantity" >/dev/null

    if (( log_readable )); then before_cross=$(wc -l < "$LOG"); else before_cross=0; fi

    DELTA=5
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X POST \
        --data-urlencode "delta=$DELTA" "$BASE/api/me/items/$RECV_IID/receive")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "POST /api/me/items/$RECV_IID/receive returns 200" 200 "$st" "$body" \
        "curl -b $CK -X POST -d delta=$DELTA $BASE/api/me/items/$RECV_IID/receive"

    expected=$(( RECV_RA + DELTA ))
    confirmed=$(curl -s -b "$CK" "$BASE/api/me/items?limit=1000" \
        | jq --argjson id "$RECV_IID" '[.[] | select(.itemId == $id)][0].quantity')
    if [[ "$confirmed" == "$expected" ]]; then
        pass=$((pass+1))
        printf 'PASS db  item %s received %s; quantity=%s\n' "$RECV_IID" "$DELTA" "$confirmed"
    else
        fail=$((fail+1))
        printf 'FAIL db  item %s post-receive quantity=%s (expected %s)\n' "$RECV_IID" "$confirmed" "$expected"
    fi

    # History must carry an op=receive row. /history is BASIC-authed via /api/inventory.
    escaped_product=$(printf '%s' "$RECV_PRODUCT" | jq -sRr @uri)
    hist=$(curl -s -u "$AUTH" "$BASE/api/inventory/history/$escaped_product")
    last_op=$(printf '%s' "$hist" | jq -r '.entries[-1].op')
    if [[ "$last_op" == "receive" ]]; then
        pass=$((pass+1))
        printf 'PASS hist last history op for item %s is "receive"\n' "$RECV_IID"
    else
        fail=$((fail+1))
        printf 'FAIL hist last history op for item %s is "%s" (expected "receive")\n' "$RECV_IID" "$last_op"
    fi

    # Crossing: server.log must carry a "Restocked email sent" line for this itemId.
    # Fire-and-forget SMTP, so poll up to 10s.
    if (( log_readable )); then
        found=0
        for _ in 1 2 3 4 5 6 7 8 9 10; do
            if tail -n "+$((before_cross + 1))" "$LOG" \
                    | grep -qE "Restocked email sent for item .*#$RECV_IID\b"; then
                found=1; break
            fi
            sleep 1
        done
        if (( found )); then
            pass=$((pass+1))
            printf 'PASS log crossing receive logged Restocked email for item %s\n' "$RECV_IID"
        else
            fail=$((fail+1))
            printf 'FAIL log no Restocked email line for item %s in server.log within 10s\n' "$RECV_IID"
        fi
    else
        printf 'SKIP log Restocked crossing check — %s not readable\n' "$LOG"
    fi

    # Non-crossing: pre is now above threshold, so a second receive must NOT fire.
    if (( log_readable )); then before_nocross=$(wc -l < "$LOG"); fi
    curl -s -b "$CK" -X POST --data-urlencode "delta=1" \
        "$BASE/api/me/items/$RECV_IID/receive" >/dev/null
    sleep 5
    if (( log_readable )); then
        if tail -n "+$((before_nocross + 1))" "$LOG" \
                | grep -qE "Restocked email sent for item .*#$RECV_IID\b"; then
            fail=$((fail+1))
            printf 'FAIL log non-crossing receive on item %s re-fired Restocked email\n' "$RECV_IID"
        else
            pass=$((pass+1))
            printf 'PASS log non-crossing receive on item %s did not re-fire Restocked email\n' "$RECV_IID"
        fi
    else
        printf 'SKIP log Restocked non-crossing check — %s not readable\n' "$LOG"
    fi

    # Restore so repeated runs don't drift inventory.
    curl -s -b "$CK" -X PUT --data-urlencode "quantity=$RECV_ORIG_QTY" \
        "$BASE/api/me/items/$RECV_IID/quantity" >/dev/null
fi

# --- /api/customer/get pagination -------------------------------

hdr_body=$(curl -s -D - -b "$CK" "$BASE/api/customer/get?limit=20&offset=0")
total=$(printf '%s' "$hdr_body" | awk 'BEGIN{IGNORECASE=1} /^X-Total-Count:/ {gsub(/\r/, ""); print $2; exit}')
body=$(printf '%s' "$hdr_body" | awk 'f; /^\r?$/ {f=1}')
page_len=$(printf '%s' "$body" | jq 'length')
if [[ -n "$total" && "$page_len" -le 20 ]]; then
    pass=$((pass+1))
    printf 'PASS page /api/customer/get limit=20 returns %s rows (X-Total-Count=%s)\n' "$page_len" "$total"
else
    fail=$((fail+1))
    printf 'FAIL page /api/customer/get limit=20 — got %s rows, X-Total-Count=%s\n' "$page_len" "$total"
fi

st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" "$BASE/api/customer/get?limit=0")
check "/api/customer/get 400 on limit=0" 400 "$st" "" "curl -b $CK $BASE/api/customer/get?limit=0"
st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" "$BASE/api/customer/get?offset=-1")
check "/api/customer/get 400 on offset=-1" 400 "$st" "" "curl -b $CK $BASE/api/customer/get?offset=-1"

# --- PUT /api/customer/update/{id} (session-auth) -----------------------

sample=$(curl -s -b "$CK" "$BASE/api/customer/get?limit=1" | jq '.[0]')
if [[ -z "$sample" || "$sample" == "null" ]]; then
    printf 'SKIP update-customer — session user owns no customers\n'
else
    UPDCID=$(printf '%s' "$sample" | jq '.customerId')
    ORIG_ADDR=$(printf '%s' "$sample" | jq -r '.address // ""')

    # empty body
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        -H 'Content-Type: application/json' --data '{}' \
        "$BASE/api/customer/update/$UPDCID")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/customer/update 400 on no fields" 400 "$st" "$body" \
        "curl -X PUT -H Content-Type:application/json --data '{}' $BASE/api/customer/update/$UPDCID"

    # blank firstName
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        -H 'Content-Type: application/json' --data '{"firstName":""}' \
        "$BASE/api/customer/update/$UPDCID")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/customer/update 400 on blank firstName" 400 "$st" "$body" "curl ... firstName="

    # age out of range
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        -H 'Content-Type: application/json' --data '{"age":151}' \
        "$BASE/api/customer/update/$UPDCID")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/customer/update 400 on age=151" 400 "$st" "$body" "curl ... age=151"

    # happy path: nudge address, round-trip
    NEW_ADDR="regression-${RANDOM}"
    resp=$(curl -s -w $'\n%{http_code}' -b "$CK" -X PUT \
        -H 'Content-Type: application/json' --data "{\"address\":\"$NEW_ADDR\"}" \
        "$BASE/api/customer/update/$UPDCID")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "PUT /api/customer/update 200 on happy path" 200 "$st" "$body" \
        "curl -X PUT -H Content-Type:application/json --data '{\"address\":\"$NEW_ADDR\"}' $BASE/api/customer/update/$UPDCID"

    confirmed=$(curl -s -b "$CK" "$BASE/api/customer/get?limit=1000" \
        | jq --argjson id "$UPDCID" -r '[.[] | select(.customerId == $id)][0].address')
    if [[ "$confirmed" == "$NEW_ADDR" ]]; then
        pass=$((pass+1))
        printf 'PASS db  customer %s address now reads "%s"\n' "$UPDCID" "$NEW_ADDR"
    else
        fail=$((fail+1))
        printf 'FAIL db  customer %s address reads "%s", expected "%s"\n' "$UPDCID" "$confirmed" "$NEW_ADDR"
    fi

    # Roll back so repeated runs don't drift the data.
    if [[ -n "$ORIG_ADDR" ]]; then
        curl -s -b "$CK" -X PUT -H 'Content-Type: application/json' \
            --data "{\"address\":\"$ORIG_ADDR\"}" \
            "$BASE/api/customer/update/$UPDCID" >/dev/null
    fi

    # unknown customer id
    st=$(curl -s -o /dev/null -w '%{http_code}' -b "$CK" -X PUT \
        -H 'Content-Type: application/json' --data '{"address":"whatever"}' \
        "$BASE/api/customer/update/999999999")
    check "PUT /api/customer/update 404 on unknown id" 404 "$st" "" \
        "curl -b $CK -X PUT $BASE/api/customer/update/999999999"
fi

# --- Superuser gate ----------------------------------------------------

# X-Superuser header on the Steve (superuser) session
super_hdr=$(curl -s -D - -b "$CK" -o /dev/null "$BASE/api/me/customers" \
    | awk 'BEGIN{IGNORECASE=1} /^X-Superuser:/ {gsub(/\r/, ""); print $2; exit}')
if [[ "$super_hdr" == "true" ]]; then
    pass=$((pass+1))
    printf 'PASS hdr X-Superuser=true for %s\n' "$SESSION_USER"
else
    fail=$((fail+1))
    printf 'FAIL hdr X-Superuser for %s = "%s" (expected true)\n' "$SESSION_USER" "$super_hdr"
fi

# Log in as Molly (non-superuser)
st=$(curl -s -o /dev/null -w '%{http_code}' -c "$MOLLY_CK" -X POST \
     --data-urlencode "username=Molly" --data-urlencode "password=chicag0" \
     "$BASE/api/login")
check "Molly can log in" 200 "$st" "" \
    "curl -c $MOLLY_CK -X POST --data-urlencode username=Molly --data-urlencode password=chicag0 $BASE/api/login"

molly_hdr=$(curl -s -D - -b "$MOLLY_CK" -o /dev/null "$BASE/api/me/customers" \
    | awk 'BEGIN{IGNORECASE=1} /^X-Superuser:/ {gsub(/\r/, ""); print $2; exit}')
if [[ "$molly_hdr" == "false" ]]; then
    pass=$((pass+1))
    printf 'PASS hdr X-Superuser=false for Molly\n'
else
    fail=$((fail+1))
    printf 'FAIL hdr X-Superuser for Molly = "%s" (expected false)\n' "$molly_hdr"
fi

# Non-superuser gated on /api/me/items/{id}/quantity
if [[ -n "${IID:-}" ]]; then
    resp=$(curl -s -w $'\n%{http_code}' -b "$MOLLY_CK" -X PUT \
        --data-urlencode "quantity=5" "$BASE/api/me/items/$IID/quantity")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "Molly PUT /api/me/items 403" 403 "$st" "$body" \
        "curl -b $MOLLY_CK -X PUT -d quantity=5 $BASE/api/me/items/$IID/quantity"
    check_json_message "Molly PUT /api/me/items returns 'superuser privilege required'" \
        "superuser privilege required" "$body" "see above"
fi

# Non-superuser gated on /api/me/items/{id}/receive
if [[ -n "${RECV_IID:-}" ]]; then
    resp=$(curl -s -w $'\n%{http_code}' -b "$MOLLY_CK" -X POST \
        --data-urlencode "delta=5" "$BASE/api/me/items/$RECV_IID/receive")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "Molly POST /api/me/items/$RECV_IID/receive 403" 403 "$st" "$body" \
        "curl -b $MOLLY_CK -X POST -d delta=5 $BASE/api/me/items/$RECV_IID/receive"
fi

# Ownership gate on /api/customer/update/{id}: Molly can't touch Steve's customers → 404.
if [[ -n "${UPDCID:-}" ]]; then
    resp=$(curl -s -w $'\n%{http_code}' -b "$MOLLY_CK" -X PUT \
        -H 'Content-Type: application/json' --data '{"address":"blocked"}' \
        "$BASE/api/customer/update/$UPDCID")
    body=$(printf '%s' "$resp" | head -n -1); st=$(printf '%s' "$resp" | tail -n1)
    check "Molly PUT /api/customer/update on Steve's customer 404" 404 "$st" "$body" \
        "curl -b $MOLLY_CK -X PUT --data '{\"address\":\"blocked\"}' $BASE/api/customer/update/$UPDCID"
fi

# --- Non-superuser UI gate on inventory.html / customers.html ---------

for page in inventory.html customers.html; do
    body=$(curl -s -b "$MOLLY_CK" "$BASE/$page")
    if printf '%s' "$body" | grep -q 'requireSuperuser'; then
        pass=$((pass+1))
        printf 'PASS ui  %s contains requireSuperuser preflight\n' "$page"
    else
        fail=$((fail+1))
        printf 'FAIL ui  %s missing requireSuperuser preflight\n' "$page"
    fi
done

echo
printf 'Totals: %d passed, %d failed\n' "$pass" "$fail"
[[ "$fail" -eq 0 ]]
