#!/usr/bin/env bash
# Regression test for the inventory REST resource (JSON API).
# Exercises: add, get, update (partial), delete, get_deleted, restore,
# history (ordering & seq), concurrency, and error cases.
# Requires the restdemo webapp deployed to GlassFish on hal9000:8080, and jq.
#
# Usage: inventory_regression.sh [--clean]
#   --clean   TRUNCATE "STEVE".inventory RESTART IDENTITY before the HTTP
#             tests, so /get isn't cluttered with rows from prior runs.
#             Defaults: PGHOST=hal9000 PGUSER=steve PGDATABASE=STEVE.
#             You still need PGPASSWORD set (or an entry in ~/.pgpass).
#
# Env:
#   BASE        Inventory base URL. Default: http://hal9000:8080/restdemo/api/inventory
#   PGHOST      --clean host.       Default: hal9000
#   PGUSER      --clean user.       Default: steve
#   PGDATABASE  --clean database.   Default: STEVE
#   PGPASSWORD  --clean password.   Default: baked-in dev password
#   PSQL        psql invocation.    Default: psql

set -u

command -v jq >/dev/null 2>&1 || { echo "FATAL: jq is required" >&2; exit 2; }

CLEAN=0
while [ $# -gt 0 ]; do
    case "$1" in
        --clean) CLEAN=1; shift ;;
        -h|--help) sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "unknown arg: $1 (try --help)" >&2; exit 2 ;;
    esac
done

BASE="${BASE:-http://hal9000:8080/restdemo/api/inventory}"
API_BASE="${BASE%/inventory}"
ROOT_BASE="${API_BASE%/api}"
CT_JSON='Content-Type: application/json'

# /api/inventory/* is BASIC-authed against GlassFish's file realm.
# AUTH is the credentials for every inventory call made via run/http_do.
# AUTH_ALT is used by a single test that verifies changedBy reflects the
# authenticated user across two distinct identities. /api/health and
# /openapi.json stay open.
AUTH="${AUTH:-alice:alice-pw-1}"
AUTH_ALT="${AUTH_ALT:-bob:bob-pw-1}"
TAG="regr_$$_$(date +%s)"
A="${TAG}_apple"
B="${TAG}_banana"
C="${TAG}_cherry"
A2="${TAG}_apple_v2"

pass=0
fail=0
HTTP_STATUS=""
HTTP_BODY=""

# JSON body builders. Product names in this script are generated and contain
# no quotes or backslashes, so naive printf is safe.
j_prod()  { printf '{"product":"%s"}' "$1"; }
j_full()  { printf '{"product":"%s","quantity":%s,"price":%s}' "$1" "$2" "$3"; }
j_qty()   { printf '{"quantity":%s}' "$1"; }
j_price() { printf '{"price":%s}' "$1"; }

# Build a copy-pasteable curl command string for display.
curl_cmd() {
    local method="$1" path="$2" body="${3-}"
    case "$method" in
        POST|PUT)
            if [ -n "$body" ]; then
                printf "curl -u %s -X %s -H '%s' --data-binary '%s' %s%s" \
                    "$AUTH" "$method" "$CT_JSON" "$body" "$BASE" "$path"
            else
                printf "curl -u %s -X %s %s%s" "$AUTH" "$method" "$BASE" "$path"
            fi ;;
        GET)
            printf "curl -u %s %s%s" "$AUTH" "$BASE" "$path" ;;
        *)
            printf "curl -u %s -X %s %s%s" "$AUTH" "$method" "$BASE" "$path" ;;
    esac
}

# run NAME EXPECTED_STATUS EXPECTED_SUBSTR METHOD PATH [BODY]
run() {
    local name="$1" want_status="$2" want_substr="$3" method="$4" path="$5" body="${6-}"
    local cmd status body_file out
    cmd=$(curl_cmd "$method" "$path" "$body")
    body_file=$(mktemp)
    if [ "$method" = POST ] || [ "$method" = PUT ]; then
        status=$(curl -sS -o "$body_file" -w '%{http_code}' \
            -u "$AUTH" -X "$method" -H "$CT_JSON" \
            --data-binary "$body" "$BASE$path")
    else
        status=$(curl -sS -o "$body_file" -w '%{http_code}' \
            -u "$AUTH" -X "$method" "$BASE$path")
    fi
    out=$(cat "$body_file"); rm -f "$body_file"

    local ok=1
    if [ "$status" != "$want_status" ]; then ok=0; fi
    if [ -n "$want_substr" ] && ! printf '%s' "$out" | grep -qF -- "$want_substr"; then ok=0; fi

    if [ "$ok" = 1 ]; then
        pass=$((pass + 1))
        printf 'PASS  %-32s  %-9s  %s\n' "$name" "[$status]" "$cmd"
    else
        fail=$((fail + 1))
        printf 'FAIL  %-32s  %-9s  %s\n      want=%s substr=%q  body=%q\n' \
            "$name" "[$status]" "$cmd" "$want_status" "$want_substr" "$out"
    fi
}

assert() {
    local name="$1" ok="$2" status="${3-}" cmd="${4-}"
    if [ "$ok" = 1 ]; then
        pass=$((pass + 1))
        printf 'PASS  %-32s  %-9s  %s\n' "$name" "[$status]" "$cmd"
    else
        fail=$((fail + 1))
        printf 'FAIL  %-32s  %-9s  %s\n' "$name" "[$status]" "$cmd"
    fi
}

# http_do METHOD PATH [BODY] -> sets $HTTP_STATUS and $HTTP_BODY globals.
# (Must not be called in $(...) or the assignments won't propagate.)
http_do() {
    local method="$1" path="$2" body="${3-}" tmp
    tmp=$(mktemp)
    if [ "$method" = POST ] || [ "$method" = PUT ]; then
        if [ -n "$body" ]; then
            HTTP_STATUS=$(curl -sS -o "$tmp" -w '%{http_code}' \
                -u "$AUTH" -X "$method" -H "$CT_JSON" \
                --data-binary "$body" "$BASE$path")
        else
            HTTP_STATUS=$(curl -sS -o "$tmp" -w '%{http_code}' \
                -u "$AUTH" -X "$method" "$BASE$path")
        fi
    else
        HTTP_STATUS=$(curl -sS -o "$tmp" -w '%{http_code}' \
            -u "$AUTH" -X "$method" "$BASE$path")
    fi
    HTTP_BODY=$(cat "$tmp"); rm -f "$tmp"
}

echo "Target: $BASE"
echo "Tag:    $TAG"
echo

# --- service + spec sanity --------------------------------------------------
# Hit the non-inventory endpoints first: if /health is DOWN the rest of the
# run won't be meaningful.
hc_tmp=$(mktemp)
hc_status=$(curl -sS -o "$hc_tmp" -w '%{http_code}' "$API_BASE/health")
hc_body=$(cat "$hc_tmp"); rm -f "$hc_tmp"
ok=1; [ "$hc_status" = 200 ] || ok=0
printf '%s' "$hc_body" | jq -e '.status=="UP" and .db=="UP"' >/dev/null 2>&1 || ok=0
assert "health: status=UP db=UP"       "$ok" "$hc_status" "curl $API_BASE/health"

oa_tmp=$(mktemp)
oa_status=$(curl -sS -o "$oa_tmp" -w '%{http_code}' "$ROOT_BASE/openapi.json")
oa_body=$(cat "$oa_tmp"); rm -f "$oa_tmp"
ok=1; [ "$oa_status" = 200 ] || ok=0
printf '%s' "$oa_body" | jq -e '.openapi | startswith("3.")' >/dev/null 2>&1 || ok=0
assert "openapi: 3.x served at root"   "$ok" "$oa_status" "curl $ROOT_BASE/openapi.json"

# --- auth sanity ------------------------------------------------------------
# /api/inventory/* is BASIC-authed. No creds -> 401. Wrong password -> 401.
# Health and openapi stay open (checked above with no -u).
na_status=$(curl -sS -o /dev/null -w '%{http_code}' "$BASE/get")
ok=1; [ "$na_status" = 401 ] || ok=0
assert "auth: unauth GET -> 401"       "$ok" "$na_status" "curl $BASE/get"

bp_status=$(curl -sS -o /dev/null -w '%{http_code}' -u alice:wrong-pw "$BASE/get")
ok=1; [ "$bp_status" = 401 ] || ok=0
assert "auth: wrong password -> 401"   "$ok" "$bp_status" "curl -u alice:wrong-pw $BASE/get"

# $AUTH must work before we start the real suite -- otherwise every run/http_do
# below would fail with a confusing 401.
au_status=$(curl -sS -o /dev/null -w '%{http_code}' -u "$AUTH" "$BASE/get")
ok=1; [ "$au_status" = 200 ] || ok=0
assert "auth: AUTH env valid"          "$ok" "$au_status" "curl -u $AUTH $BASE/get"

if [ "$CLEAN" = 1 ]; then
    : "${PSQL:=psql}"
    : "${PGHOST:=hal9000}"
    : "${PGUSER:=steve}"
    : "${PGDATABASE:=STEVE}"
    : "${PGPASSWORD:=chicag0}"
    export PGHOST PGUSER PGDATABASE PGPASSWORD
    echo "Clean:  $PSQL -h $PGHOST -U $PGUSER -d $PGDATABASE -c TRUNCATE..."
    if ! $PSQL -v ON_ERROR_STOP=1 \
            -c 'TRUNCATE "STEVE".inventory, "STEVE".customer RESTART IDENTITY' >/dev/null; then
        echo "FATAL: --clean truncate failed (set PGPASSWORD or configure ~/.pgpass)" >&2
        exit 2
    fi
fi
echo

echo "=============================================================================="
echo "Inventory tests"
echo "=============================================================================="

# --- happy path ------------------------------------------------------------
run "add A"                200 "\"product\":\"$A\""   POST /add "$(j_full "$A" 1 1.00)"
run "add B"                200 "\"product\":\"$B\""   POST /add "$(j_full "$B" 2 2.00)"
run "add C defaults"       200 "\"product\":\"$C\""   POST /add "$(j_prod "$C")"

run "get has A"            200 "\"product\":\"$A\""   GET "/get?q=$TAG"
run "get has B"            200 "\"product\":\"$B\""   GET "/get?q=$TAG"
run "get has C"            200 "\"product\":\"$C\""   GET "/get?q=$TAG"

# Defaults applied when quantity/price omitted on /add.
http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg p "$C" \
    '[.[] | select(.product==$p and .quantity==0 and .price==0)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "add defaults: C qty=0 price=0" "$ok" "$HTTP_STATUS" "$cmd_get"

run "update A rename -> A2" 200 "updated"              PUT    "/update/$A"     "$(j_prod "$A2")"
run "get has A2"            200 "\"product\":\"$A2\"" GET "/get?q=$TAG"

run "delete B"              200 "removed"              DELETE "/delete/$B"
run "get_deleted shows B"   200 "\"product\":\"$B\"" GET /get_deleted

# get_deleted: B must carry deleted=true; A2/C must carry deleted=false.
http_do GET /get_deleted; cmd_gd=$(curl_cmd GET /get_deleted)
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg p "$B" \
    '[.[] | select(.product==$p and .deleted==true)] | length == 1' \
    >/dev/null 2>&1 || ok=0
printf '%s' "$HTTP_BODY" | jq -e --arg p "$A2" \
    '[.[] | select(.product==$p and .deleted==false)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "get_deleted: B deleted, A2 alive" "$ok" "$HTTP_STATUS" "$cmd_gd"

run "history A2 has add"    200 "\"op\":\"add\""      GET "/history/$A2"
run "history A2 has update" 200 "\"op\":\"update\""   GET "/history/$A2"
run "history B has delete"  200 "\"op\":\"delete\""   GET "/history/$B"

# --- partial update: qty-only, price-only, carry-forward ------------------
P="${TAG}_part"
run "partial: add P"        200 "\"product\":\"$P\""  POST /add "$(j_full "$P" 7 3.50)"
run "partial: qty only"     200 "updated"             PUT "/update/$P" "$(j_qty 42)"
run "partial: price only"   200 "updated"             PUT "/update/$P" "$(j_price 9.99)"

http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg p "$P" \
    '[.[] | select(.product==$p and .quantity==42 and .price==9.99)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "partial: P qty=42 price=9.99" "$ok" "$HTTP_STATUS" "$cmd_get"

# --- pagination + search --------------------------------------------------
# All regression products share the $TAG prefix, so ?q=$TAG filters to only
# this run's rows and is stable even if prior runs left data behind.
run "page: q filters to tag"  200 "\"product\":\"$A2\"" GET "/get?q=$TAG"

# Limit truncates the array; X-Total-Count still reports the unlimited total.
ptmp=$(mktemp); phdr=$(mktemp)
pstatus=$(curl -sS -o "$ptmp" -D "$phdr" -w '%{http_code}' -u "$AUTH" "$BASE/get?q=$TAG&limit=1")
pbody=$(cat "$ptmp"); rm -f "$ptmp"
ptotal=$(grep -i '^X-Total-Count:' "$phdr" | awk '{print $2}' | tr -d '\r'); rm -f "$phdr"
n=$(printf '%s' "$pbody" | jq '[.[]] | length')
ok=1
[ "$pstatus" = 200 ] || ok=0
[ "$n" = 1 ] || ok=0
[ "${ptotal:-0}" -ge 3 ] || ok=0  # A2 + C + P at minimum
assert "page: limit=1 + X-Total-Count>=3" "$ok" "$pstatus" "$(curl_cmd GET "/get?q=$TAG&limit=1")"

# offset skips. Fetch two distinct pages and verify they don't overlap.
p1=$(curl -sS -u "$AUTH" "$BASE/get?q=$TAG&limit=1&offset=0" | jq -r '.[0].product')
p2=$(curl -sS -u "$AUTH" "$BASE/get?q=$TAG&limit=1&offset=1" | jq -r '.[0].product')
ok=1
[ -n "$p1" ] && [ -n "$p2" ] && [ "$p1" != "$p2" ] || ok=0
assert "page: offset moves to next row"   "$ok" "200/200" "$(curl_cmd GET "/get?q=$TAG&limit=1&offset=[0,1]")"

run "page: limit=0 -> 400"    400 "limit must be between" GET "/get?limit=0"
run "page: limit=1001 -> 400" 400 "limit must be between" GET "/get?limit=1001"
run "page: offset=-1 -> 400"  400 "offset must be"        GET "/get?offset=-1"

# --- history: ordering & seq numbering ------------------------------------
# Dedicated fixture to observe a full add -> update -> delete chain so we
# can pin the ordering invariant and 1-based seq numbering.
H="${TAG}_hist"
H2="${TAG}_hist_v2"
run "hist fixture: add"     200 "\"product\":\"$H\""  POST /add "$(j_prod "$H")"
run "hist fixture: rename"  200 "updated"             PUT "/update/$H"  "$(j_prod "$H2")"
run "hist fixture: delete"  200 "removed"             DELETE "/delete/$H2"

http_do GET "/history/$H2"; cmd_hist=$(curl_cmd GET "/history/$H2")
ops=$(printf '%s' "$HTTP_BODY"  | jq -c '[.entries[].op]')
seqs=$(printf '%s' "$HTTP_BODY" | jq -c '[.entries[].seq]')

ok=1; [ "$ops" = '["add","update","delete"]' ] || ok=0
assert "history ops == [add,update,delete]" "$ok" "$HTTP_STATUS" "$cmd_hist"

ok=1; [ "$seqs" = '[1,2,3]' ] || ok=0
assert "history seq == [1,2,3]"             "$ok" "$HTTP_STATUS" "$cmd_hist"

# Single itemId across the chain (rename keeps the item identity).
n_ids=$(printf '%s' "$HTTP_BODY" | jq -r '.itemId' | wc -l)
ok=1; [ "$n_ids" = 1 ] || ok=0
assert "history itemId: single value"        "$ok" "$HTTP_STATUS" "$cmd_hist"

# Every audit row carries the authenticated user's name. With AUTH=alice:...
# all three fixture ops were performed by alice.
auth_user="${AUTH%%:*}"
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg u "$auth_user" \
    '[.entries[] | select((.changedBy // null) == null)] | length == 0' \
    >/dev/null 2>&1 || ok=0
printf '%s' "$HTTP_BODY" | jq -e --arg u "$auth_user" \
    '[.entries[] | select(.changedBy==$u)] | length == 3' \
    >/dev/null 2>&1 || ok=0
assert "history: changedBy == $auth_user x3"  "$ok" "$HTTP_STATUS" "$cmd_hist"

# Two-identity audit. Have AUTH_ALT (bob by default) touch the same item and
# verify the new row carries bob's identity, not alice's. Uses direct curl
# so the run/http_do AUTH plumbing stays untouched.
AU="${TAG}_authdiff"
curl -sS -o /dev/null -u "$AUTH" -X POST -H "$CT_JSON" \
    --data-binary "$(j_prod "$AU")" "$BASE/add"
curl -sS -o /dev/null -u "$AUTH_ALT" -X PUT -H "$CT_JSON" \
    --data-binary "$(j_qty 5)" "$BASE/update/$AU"
http_do GET "/history/$AU"; cmd_hist=$(curl_cmd GET "/history/$AU")
alt_user="${AUTH_ALT%%:*}"
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg a "$auth_user" --arg b "$alt_user" \
    '([.entries[] | select(.op=="add"    and .changedBy==$a)] | length == 1)
     and ([.entries[] | select(.op=="update" and .changedBy==$b)] | length == 1)' \
    >/dev/null 2>&1 || ok=0
assert "history: two-user changedBy ($auth_user,$alt_user)" "$ok" "$HTTP_STATUS" "$cmd_hist"
curl -sS -o /dev/null -u "$AUTH" -X DELETE "$BASE/delete/$AU" >/dev/null 2>&1

# --- restore --------------------------------------------------------------
# Happy path recreates a deleted product, carrying forward quantity/price.
# Already-current restore is 404 "No deleted product" (the lookup is
# WHERE is_current AND product IS NULL AND previous_value=?, so a current
# row by the same name simply doesn't match). 409 only fires on a
# unique-violation race, which this sequential script can't reliably force.
R="${TAG}_restore_me"
run "restore: setup add"        200 "\"product\":\"$R\""      POST /add "$(j_full "$R" 11 4.25)"
run "restore: setup delete"     200 "removed"                 DELETE "/delete/$R"
run "restore happy"             200 "restored"                POST "/restore/$R"
run "restore: $R in /get"       200 "\"product\":\"$R\""      GET "/get?q=$TAG"

# Carry-forward: restored row must keep the pre-delete qty=11, price=4.25.
http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg p "$R" \
    '[.[] | select(.product==$p and .quantity==11 and .price==4.25)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "restore: carry-forward qty/price"   "$ok" "$HTTP_STATUS" "$cmd_get"

run "restore already-current"   404 "No deleted product"      POST "/restore/$R"
run "restore missing"           404 "No deleted product"      POST "/restore/${TAG}_never"

# History after add -> delete -> restore: one itemId, three ops in order.
http_do GET "/history/$R"; cmd_hist=$(curl_cmd GET "/history/$R")
ops=$(printf '%s' "$HTTP_BODY" | jq -c '[.entries[].op]')
ok=1; [ "$ops" = '["add","delete","restore"]' ] || ok=0
assert "restore: history [add,delete,restore]" "$ok" "$HTTP_STATUS" "$cmd_hist"

# --- error / edge cases ----------------------------------------------------
# An empty request body is rejected by Grizzly before reaching the resource,
# so the status is 400 but the body is GlassFish's HTML error page -- hence
# no substring assertion here. The resource-level "null/empty" branch is
# covered by the two tests below.
run "add empty body"        400 ""                POST /add ""
run "add missing product"   400 "must not be blank" POST /add '{}'
run "add empty product"     400 "must not be blank" POST /add '{"product":""}'
run "add negative qty"      400 "must be greater than or equal to 0"   POST /add '{"product":"neg","quantity":-1}'
run "add negative price"    400 "must be greater than or equal to 0.0" POST /add '{"product":"neg","price":-1.5}'
run "add duplicate -> 409"  409 "already exists"  POST /add "$(j_prod "$A2")"

run "update no fields"        400 "At least one"   PUT    "/update/$A2"         '{}'
run "update missing product"  404 "Product not found" PUT "/update/${TAG}_nope" "$(j_prod "whatever")"
run "delete missing product"  404 "Product not found" DELETE "/delete/${TAG}_nope"
run "history missing product" 404 "No item with value" GET  "/history/${TAG}_nope"

# --- concurrency -----------------------------------------------------------
# The inventory table is append-only: an update is an INSERT selecting the
# current "latest" row. Two parallel renames of the same product may:
#   both land (both saw the same baseline, trigger flips is_current),
#   loser sees winner's row first and returns 404,
#   loser hits the unique index on (product) WHERE is_current -> 409.
# All three are legitimate; what must NOT happen is a 500, or /get showing
# the pre-update name as current.
CU="${TAG}_concur"
CU_A="${CU}_va"
CU_B="${CU}_vb"
run "concurrent: add base"    200 "\"product\":\"$CU\""    POST /add "$(j_prod "$CU")"

ctmp=$(mktemp -d)
curl -sS -o "$ctmp/a.body" -w '%{http_code}' \
    -u "$AUTH" -X PUT -H "$CT_JSON" \
    --data-binary "$(j_prod "$CU_A")" "$BASE/update/$CU" > "$ctmp/a.code" &
curl -sS -o "$ctmp/b.body" -w '%{http_code}' \
    -u "$AUTH" -X PUT -H "$CT_JSON" \
    --data-binary "$(j_prod "$CU_B")" "$BASE/update/$CU" > "$ctmp/b.code" &
wait
ac=$(cat "$ctmp/a.code"); bc=$(cat "$ctmp/b.code")
rm -rf "$ctmp"

cmd_a=$(curl_cmd PUT "/update/$CU" "$(j_prod "$CU_A")")
cmd_b=$(curl_cmd PUT "/update/$CU" "$(j_prod "$CU_B")")
cmd_get=$(curl_cmd GET "/get?q=$TAG")
cmd_hist=$(curl_cmd GET "/history/$CU")

ok_a=1; case "$ac" in 200|404|409) ;; *) ok_a=0;; esac
ok_b=1; case "$bc" in 200|404|409) ;; *) ok_b=0;; esac
assert "concurrent update A"          "$ok_a" "$ac"      "$cmd_a &"
assert "concurrent update B"          "$ok_b" "$bc"      "$cmd_b &"

if [ "$ac" = 200 ] || [ "$bc" = 200 ]; then winner=1; else winner=0; fi
assert "concurrent: a winner"         "$winner" "$ac/$bc" "$cmd_a & $cmd_b & wait"

http_do GET "/get?q=$TAG"; gs="$HTTP_STATUS"; get_body="$HTTP_BODY"
has_new=0
printf '%s' "$get_body" | grep -qF "\"product\":\"$CU_A\"" && has_new=1
printf '%s' "$get_body" | grep -qF "\"product\":\"$CU_B\"" && has_new=1
assert "concurrent: winner in /get"   "$has_new" "$gs" "$cmd_get"

# Pre-update name must no longer be current. Exact-match on product field
# so CU_A/CU_B (which share CU as prefix) don't masquerade as CU.
no_stale=1
printf '%s' "$get_body" | grep -qF "\"product\":\"$CU\"" && no_stale=0
assert "concurrent: old gone from /get" "$no_stale" "$gs" "$cmd_get"

# Every 200 update must have inserted an audit row (even a lost-update
# loser). History 'to' field carries the new product name on update rows.
http_do GET "/history/$CU"; hs="$HTTP_STATUS"; hist_body="$HTTP_BODY"
if [ "$ac" = 200 ]; then
    ok=0
    printf '%s' "$hist_body" | jq -e --arg p "$CU_A" \
        '[.entries[] | select(.op=="update" and .to==$p)] | length >= 1' \
        >/dev/null 2>&1 && ok=1
    assert "concurrent: A in history" "$ok" "$hs" "$cmd_hist"
fi
if [ "$bc" = 200 ]; then
    ok=0
    printf '%s' "$hist_body" | jq -e --arg p "$CU_B" \
        '[.entries[] | select(.op=="update" and .to==$p)] | length >= 1' \
        >/dev/null 2>&1 && ok=1
    assert "concurrent: B in history" "$ok" "$hs" "$cmd_hist"
fi
# If both won, the audit trail must contain both renames -- the whole
# point of an append-only schema under a lost-update race.
if [ "$ac" = 200 ] && [ "$bc" = 200 ]; then
    ok=0
    printf '%s' "$hist_body" | jq -e --arg a "$CU_A" --arg b "$CU_B" \
        '([.entries[] | select(.op=="update" and .to==$a)] | length >= 1)
         and ([.entries[] | select(.op=="update" and .to==$b)] | length >= 1)' \
        >/dev/null 2>&1 && ok=1
    assert "concurrent: both in history" "$ok" "$hs" "$cmd_hist"
fi

# Parallel adds of distinct products: every one must land (different
# product names, so no unique-index collision). Use N<=9 so that the
# shared prefix "${TAG}_par_" does not alias (par_1 would be a substring
# of par_10).
N=5
atmp=$(mktemp -d)
for i in $(seq 1 $N); do
    curl -sS -o "$atmp/body.$i" -w '%{http_code}' \
        -u "$AUTH" -X POST -H "$CT_JSON" \
        --data-binary "$(j_prod "${TAG}_par_$i")" "$BASE/add" > "$atmp/code.$i" &
done
wait
all200=1
for i in $(seq 1 $N); do
    c=$(cat "$atmp/code.$i")
    [ "$c" = 200 ] || all200=0
done
if [ "$all200" = 1 ]; then adds_status="200x$N"; else adds_status="mixed"; fi
cmd_par=$(curl_cmd POST /add "$(j_prod "${TAG}_par_<i>")")
assert "concurrent adds OK"           "$all200" "$adds_status" "$cmd_par & x$N"

http_do GET "/get?q=$TAG"; gs2="$HTTP_STATUS"; get_body="$HTTP_BODY"
cmd_get=$(curl_cmd GET "/get?q=$TAG")
missing=0
for i in $(seq 1 $N); do
    printf '%s' "$get_body" | grep -qF "\"product\":\"${TAG}_par_$i\"" \
        || missing=$((missing + 1))
done
if [ "$missing" = 0 ]; then no_missing=1; else no_missing=0; fi
assert "concurrent adds in /get"      "$no_missing" "$gs2" "$cmd_get"
rm -rf "$atmp"

# --- cleanup (leaves deletion rows; that's intended audit behavior) --------
run "delete A2"             200 "removed"     DELETE "/delete/$A2"
run "delete C"              200 "removed"     DELETE "/delete/$C"
run "delete P"              200 "removed"     DELETE "/delete/$P"

# Silent cleanup. $R may or may not still be current (restore may not have
# landed if the endpoint regressed); concurrency winners likewise. Ignore
# non-200 responses.
curl -sS -o /dev/null -u "$AUTH" -X DELETE "$BASE/delete/$R"    >/dev/null 2>&1
curl -sS -o /dev/null -u "$AUTH" -X DELETE "$BASE/delete/$CU_A" >/dev/null 2>&1
curl -sS -o /dev/null -u "$AUTH" -X DELETE "$BASE/delete/$CU_B" >/dev/null 2>&1
for i in $(seq 1 $N); do
    curl -sS -o /dev/null -u "$AUTH" -X DELETE "$BASE/delete/${TAG}_par_$i" >/dev/null 2>&1
done

echo
echo "=============================================================================="
echo "Customer tests"
echo "=============================================================================="
echo

# Swap BASE for the customer section; run/http_do/curl_cmd all read $BASE
# at call time, so no helper refactoring is needed. BASE is restored at the
# end of this section.
INV_BASE="$BASE"
BASE="$API_BASE/customer"

# JSON body builders for customer. Values here are generated and contain no
# quotes or backslashes, so naive printf is safe (same assumption as above).
j_cust_full()  { printf '{"firstName":"%s","lastName":"%s","address":"%s","age":%s}' "$1" "$2" "$3" "$4"; }
j_cust_first() { printf '{"firstName":"%s"}' "$1"; }
j_cust_addr()  { printf '{"address":"%s"}' "$1"; }
j_cust_age()   { printf '{"age":%s}' "$1"; }

# add_cust OUT_VAR FIRST LAST ADDR AGE
# Posts a customer and sets OUT_VAR to the returned customer_id (or 0 on
# failure, so downstream path builds stay syntactically valid). Registers
# one pass/fail for the add itself.
add_cust() {
    local out="$1" first="$2" last="$3" addr="$4" age="$5"
    local body cmd cid ok=1
    body=$(j_cust_full "$first" "$last" "$addr" "$age")
    cmd=$(curl_cmd POST /add "$body")
    http_do POST /add "$body"
    cid=$(printf '%s' "$HTTP_BODY" | jq -r '.customerId // empty')
    [ "$HTTP_STATUS" = 200 ] || ok=0
    [ -n "$cid" ] || ok=0
    assert "add $first $last"             "$ok" "$HTTP_STATUS" "$cmd"
    eval "$out=\${cid:-0}"
}

# --- auth sanity ----------------------------------------------------------
# /api/customer/* is BASIC-authed with the same inventory-user role, so
# alice/bob work unchanged. No creds -> 401. Wrong password -> 401.
na_status=$(curl -sS -o /dev/null -w '%{http_code}' "$BASE/get")
ok=1; [ "$na_status" = 401 ] || ok=0
assert "customer auth: unauth GET -> 401"    "$ok" "$na_status" "curl $BASE/get"

bp_status=$(curl -sS -o /dev/null -w '%{http_code}' -u alice:wrong-pw "$BASE/get")
ok=1; [ "$bp_status" = 401 ] || ok=0
assert "customer auth: wrong password -> 401" "$ok" "$bp_status" "curl -u alice:wrong-pw $BASE/get"

au_status=$(curl -sS -o /dev/null -w '%{http_code}' -u "$AUTH" "$BASE/get")
ok=1; [ "$au_status" = 200 ] || ok=0
assert "customer auth: AUTH env valid"        "$ok" "$au_status" "curl -u $AUTH $BASE/get"

# Tag business fields so ?q=$TAG filters to only this run's customers --
# the table may already hold seed rows from prior runs or earlier bootstrap.
CLAST="${TAG}_cust"
CADDR="${TAG}_addr"

# --- happy path -----------------------------------------------------------
add_cust CID_A "Alice"   "$CLAST" "100 Oak St, $CADDR"  30
add_cust CID_B "Bob"     "$CLAST" "200 Pine St, $CADDR" 45
add_cust CID_C "Charlie" "$CLAST" "300 Elm St, $CADDR"  55

run "get has Alice"           200 "\"firstName\":\"Alice\""   GET "/get?q=$TAG"
run "get has Bob"             200 "\"firstName\":\"Bob\""     GET "/get?q=$TAG"
run "get has Charlie"         200 "\"firstName\":\"Charlie\"" GET "/get?q=$TAG"

# --- partial update: firstName-only, age-only, address-only ---------------
run "update: firstName only"  200 "updated" PUT "/update/$CID_A" "$(j_cust_first "Alicia")"
run "update: age only"        200 "updated" PUT "/update/$CID_A" "$(j_cust_age 31)"
run "update: address only"    200 "updated" PUT "/update/$CID_A" "$(j_cust_addr "999 Updated St, $CADDR")"

# Partial updates must carry forward untouched fields (lastName here).
http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg id "$CID_A" --arg l "$CLAST" \
    '[.[] | select((.customerId|tostring)==$id and .firstName=="Alicia" and .age==31 and .lastName==$l)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "partial: Alicia age=31 lastName preserved" "$ok" "$HTTP_STATUS" "$cmd_get"

# --- soft delete + get_deleted reconstruction -----------------------------
run "delete Bob"              200 "removed" DELETE "/delete/$CID_B"

# Deleted Bob must no longer appear in /get.
http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg id "$CID_B" \
    '[.[] | select((.customerId|tostring)==$id)] | length == 0' \
    >/dev/null 2>&1 || ok=0
assert "deleted Bob absent from /get"       "$ok" "$HTTP_STATUS" "$cmd_get"

# get_deleted reconstructs Bob's pre-delete fields from the previous_value
# JSON snapshot that /delete writes.
http_do GET /get_deleted; cmd_gd=$(curl_cmd GET /get_deleted)
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg id "$CID_B" \
    '[.[] | select((.customerId|tostring)==$id and .deleted==true and .firstName=="Bob" and .age==45)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "get_deleted: Bob reconstructed"      "$ok" "$HTTP_STATUS" "$cmd_gd"

# Alicia is still alive in get_deleted (deleted=false).
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg id "$CID_A" \
    '[.[] | select((.customerId|tostring)==$id and .deleted==false)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "get_deleted: Alicia alive"           "$ok" "$HTTP_STATUS" "$cmd_gd"

# --- restore --------------------------------------------------------------
run "restore Bob"             200 "restored"              POST "/restore/$CID_B"
run "restore already-current" 404 "No deleted customer"   POST "/restore/$CID_B"
run "restore missing id"      404 "No deleted customer"   POST "/restore/9999999999"

# Restored Bob keeps his original fields (round-tripped through JSON).
http_do GET "/get?q=$TAG"; cmd_get=$(curl_cmd GET "/get?q=$TAG")
ok=1
printf '%s' "$HTTP_BODY" | jq -e --arg id "$CID_B" \
    '[.[] | select((.customerId|tostring)==$id and .firstName=="Bob" and .age==45)] | length == 1' \
    >/dev/null 2>&1 || ok=0
assert "restore: Bob fields intact"          "$ok" "$HTTP_STATUS" "$cmd_get"

# --- history --------------------------------------------------------------
http_do GET "/history/$CID_B"; cmd_hist=$(curl_cmd GET "/history/$CID_B")
ops=$(printf '%s' "$HTTP_BODY" | jq -c '[.entries[].op]')
ok=1; [ "$ops" = '["add","delete","restore"]' ] || ok=0
assert "history: Bob [add,delete,restore]"   "$ok" "$HTTP_STATUS" "$cmd_hist"

# Alicia: add + three partial updates.
http_do GET "/history/$CID_A"; cmd_hist=$(curl_cmd GET "/history/$CID_A")
ops=$(printf '%s' "$HTTP_BODY" | jq -c '[.entries[].op]')
ok=1; [ "$ops" = '["add","update","update","update"]' ] || ok=0
assert "history: Alicia [add,update x3]"     "$ok" "$HTTP_STATUS" "$cmd_hist"

seqs=$(printf '%s' "$HTTP_BODY" | jq -c '[.entries[].seq]')
ok=1; [ "$seqs" = '[1,2,3,4]' ] || ok=0
assert "history: seq == [1..4]"              "$ok" "$HTTP_STATUS" "$cmd_hist"

# --- validation errors ----------------------------------------------------
# Empty body is rejected by Grizzly before reaching the resource, same as
# inventory -- status is 400 but body is the GlassFish HTML error page.
run "add empty body"          400 ""                        POST /add ""
run "add missing firstName"   400 "must not be blank"       POST /add '{"lastName":"X","age":30}'
run "add missing lastName"    400 "must not be blank"       POST /add '{"firstName":"X","age":30}'
run "add blank firstName"     400 "must not be blank"       POST /add '{"firstName":"","lastName":"X","age":30}'
run "add missing age"         400 "must not be null"        POST /add '{"firstName":"X","lastName":"Y"}'
run "add negative age"        400 "must be greater than or equal to 0"  POST /add '{"firstName":"X","lastName":"Y","age":-1}'
run "add age too high"        400 "must be less than or equal to 150"   POST /add '{"firstName":"X","lastName":"Y","age":200}'

# --- update edge cases + not-found ----------------------------------------
run "update no fields"        400 "At least one"            PUT "/update/$CID_A" '{}'
run "update blank firstName"  400 "firstName must be"       PUT "/update/$CID_A" '{"firstName":""}'
run "update age out of range" 400 "age must be"             PUT "/update/$CID_A" '{"age":200}'
run "update missing customer" 404 "Customer 9999999999 not found" PUT "/update/9999999999" "$(j_cust_first "nobody")"
run "delete missing customer" 404 "Customer 9999999999 not found" DELETE "/delete/9999999999"
run "history missing customer" 404 "No customer with id"    GET "/history/9999999999"

# --- pagination + search --------------------------------------------------
run "page: q filters to tag"  200 "\"lastName\":\"$CLAST\"" GET "/get?q=$TAG"
run "page: limit=0 -> 400"    400 "limit must be between"   GET /get?limit=0
run "page: limit=1001 -> 400" 400 "limit must be between"   GET /get?limit=1001
run "page: offset=-1 -> 400"  400 "offset must be"          GET "/get?offset=-1"

# limit=1 truncates the array but X-Total-Count still reports the unlimited
# total for the tag-filtered query (Alicia + Bob + Charlie minimum).
ptmp=$(mktemp); phdr=$(mktemp)
pstatus=$(curl -sS -o "$ptmp" -D "$phdr" -w '%{http_code}' -u "$AUTH" "$BASE/get?q=$TAG&limit=1")
pbody=$(cat "$ptmp"); rm -f "$ptmp"
ptotal=$(grep -i '^X-Total-Count:' "$phdr" | awk '{print $2}' | tr -d '\r'); rm -f "$phdr"
n=$(printf '%s' "$pbody" | jq '[.[]] | length')
ok=1
[ "$pstatus" = 200 ] || ok=0
[ "$n" = 1 ] || ok=0
[ "${ptotal:-0}" -ge 3 ] || ok=0
assert "page: limit=1 + X-Total-Count>=3"   "$ok" "$pstatus" "$(curl_cmd GET "/get?q=$TAG&limit=1")"

# offset moves to the next row; the two single-row pages must disagree.
p1=$(curl -sS -u "$AUTH" "$BASE/get?q=$TAG&limit=1&offset=0" | jq -r '.[0].customerId')
p2=$(curl -sS -u "$AUTH" "$BASE/get?q=$TAG&limit=1&offset=1" | jq -r '.[0].customerId')
ok=1
[ -n "$p1" ] && [ -n "$p2" ] && [ "$p1" != "$p2" ] || ok=0
assert "page: offset moves to next row"      "$ok" "200/200" "$(curl_cmd GET "/get?q=$TAG&limit=1&offset=[0,1]")"

# --- cleanup (append-only schema: audit rows persist) ---------------------
run "delete Alicia"           200 "removed" DELETE "/delete/$CID_A"
run "delete Bob (final)"      200 "removed" DELETE "/delete/$CID_B"
run "delete Charlie"          200 "removed" DELETE "/delete/$CID_C"

# Restore BASE so anything appended after this stanza still hits inventory.
BASE="$INV_BASE"

echo
echo "passed=$pass failed=$fail"
[ "$fail" -eq 0 ]
