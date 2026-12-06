# restdemo

[![CI](https://github.com/swatson1000000/restdemo/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/swatson1000000/restdemo/actions/workflows/ci.yml)
[![SpotBugs](https://img.shields.io/badge/SpotBugs-enabled-6DB33F?logo=openjdk&logoColor=white)](https://spotbugs.github.io/)

A JAX-RS CRUD service backed by Postgres. Three REST resources:
**inventory** (products) and **customer** (people) use an append-only
history pattern; **orders** (linking customers to inventory items) is
mutable with audit columns and state-transition endpoints. A fourth
table, **users**, drives a parallel form-based login flow and a small
web UI. Deployed to GlassFish 8 on `hal9000:8080`; all data lives in
schema `"REST"` on Postgres 19 running on `deepthought:5432`.

Base URLs — internal LAN (dev):

- `https://hal9000:8181/restdemo/api/inventory`
- `https://hal9000:8181/restdemo/api/customer`
- `https://hal9000:8181/restdemo/api/orders`
- `https://hal9000:8181/restdemo/api/user`
- `https://hal9000:8181/restdemo/api/login`, `/api/logout`, and `/api/me/*` — session-backed
- `https://hal9000:8181/restdemo/{login,landing,customer-orders,new-order,add-customer,maintenance,password,inventory,customers}.html` — web UI

Public URL (DuckDNS → router WAN:443 → hal9000:8181; Let's Encrypt cert):

- `https://swatson-home.duckdns.org/restdemo/...`

HTTP on `:8080` still binds but every path is marked `CONFIDENTIAL` in
`web.xml`, so plaintext requests get a `302` to the matching HTTPS URL
before any auth check or body is served. The JSESSIONID cookie carries
`Secure; HttpOnly`, so the browser won't send it over plaintext.

`/api/inventory/*` and `/api/orders/*` require **BASIC auth** against
GlassFish's file realm (role `inventory-user`). `/api/customer/*` and
`/api/user/*` are **dual-authed** by `ApiAuthFilter`: a logged-in
JSESSIONID session takes precedence, otherwise the filter falls back
to BASIC via `HttpServletRequest.login()` (same file realm, same
`inventory-user` role). Session callers to `/api/customer/*` are
auto-scoped to their own rows (`username = session user` on write,
owner filter on read); session callers to `/api/user/*` can hit the
superuser-restricted paths only when their session flag says so. `/api/health`, `/openapi.json`, the login
endpoint, the `/api/me/*` session API, and the HTML pages stay open at
the container level — `/api/me/*` does its own session-based auth
check, and a servlet filter (`SessionAuthFilter`) redirects the
session-only HTML pages to `login.html` when no session exists. See
[Authentication](#authentication) and
[Users and session login](#users-and-session-login) below.

## What's in the box

Every write — `add`, `update`, `delete`, `restore` — appends a row to
the resource's table. UPDATEs and DELETEs never touch existing rows.
Each row records the state after the op and a pointer back to the
previous value, so the full lifecycle of a product or customer (across
renames, edits, and soft-deletes) is recoverable from
`GET /history/...`.

## Data model

Table `"REST".inventory`:

| column           | type          | notes                                      |
|------------------|---------------|--------------------------------------------|
| `id`             | bigserial PK  | row-level ordering                         |
| `item_id`        | bigint        | stable identity of a logical product       |
| `product`        | text          | current name (NULL on delete rows)         |
| `previous_value` | text          | previous name (on update/delete/restore)   |
| `op`             | text          | `add` \| `update` \| `delete` \| `restore` \| `receive` |
| `changed_at`     | timestamptz   | server time of insert                      |
| `is_current`     | boolean       | TRUE on exactly one row per `item_id`      |
| `quantity`       | integer       | NOT NULL DEFAULT 0                         |
| `price`          | numeric(10,2) | NOT NULL DEFAULT 0                         |
| `reorder_at`     | integer       | NOT NULL DEFAULT 0. Low-stock threshold; `0` disables the alert for that row. Carried forward on every `op` so the setting survives rename/quantity/price edits and a delete→restore round-trip. Drives `/inventory/low` and the red row highlighting in `inventory.html`. |
| `changed_by`     | text          | NOT NULL DEFAULT `'anonymous'`; filled from `SecurityContext.getUserPrincipal()` on each insert. With auth enabled this is the authenticated username (`alice`, `bob`, ...). |

Schema-level invariants:

- **Partial unique index** on `(product) WHERE is_current AND product IS NOT NULL`.
  No two current rows can share a product name. Violation returns
  SQLSTATE 23505 → HTTP 409.
- **Trigger `inv_make_current`** fires on insert: sets the new row's
  `is_current` to TRUE and flips the previous current row for the same
  `item_id` to FALSE. The audit trail is therefore one `item_id` chain
  with exactly one `is_current=TRUE` row.
- **CHECK constraint `inventory_quantity_nonneg`** rejects
  `quantity < 0` at the DB layer. All user-facing paths already reject
  negative quantities in Java; the constraint is a backstop against
  bugs in future paths or direct SQL.

Renames keep the same `item_id`; `item_id` is only allocated on `add`.
`GET /history` resolves the `item_id` for a given name via
`product=? OR previous_value=?` (most recent match), so history is
reachable from both the old and new name after a rename.

## Endpoints

All requests and responses are `application/json`. Error responses have
the shape `{"message": "..."}`.

| Method | Path                 | Request body        | 200 body            | Notes                                                     |
|--------|----------------------|---------------------|---------------------|-----------------------------------------------------------|
| POST   | `/add`               | `ProductCreate`     | `Product` echo      | `quantity`/`price`/`reorderAt` default to 0.              |
| GET    | `/get`               | —                   | `[Product]`         | Current, non-deleted rows, ordered by `item_id`.          |
| GET    | `/get_deleted`       | —                   | `[ProductSnapshot]` | All `is_current` rows; deleted rows surface `previous_value` as `product` with `"deleted": true`. |
| GET    | `/low`               | —                   | `[Product]`         | Current, non-deleted rows where `reorder_at > 0 AND quantity <= reorder_at`, ordered by deficit (most-under first), then product name. Paginated via `?limit` (`[1, 1000]`, default `100`) and `?offset` (`>= 0`, default `0`); `X-Total-Count` header. |
| PUT    | `/update/{product}`  | `Product` (partial) | `Message`           | `COALESCE(?, col)`: nulls = unchanged. Accepts `reorderAt` (rejected with 400 if `< 0`). |
| DELETE | `/delete/{product}`  | —                   | `Message`           | Appends an `op=delete` row with `product=NULL`, carrying forward `quantity`/`price`/`reorder_at`. |
| POST   | `/restore/{product}` | —                   | `Message`           | Finds the deleted row for `product` and reinstates it; carries forward `quantity`/`price`/`reorder_at` from the delete row. |
| GET    | `/history/{product}` | —                   | `HistoryResponse`   | All rows for the resolved `item_id`, in insert order.     |
| PUT    | `/bulk`              | `[BulkItemUpdate]`  | `Message`           | Transactional, all-or-nothing partial update across many items. Body is a JSON array of `{itemId, product?, quantity?, price?, reorderAt?}`; nulls are carried forward via `COALESCE` (same semantics as `/update/{product}`). Caps at 1000 items/call. 400 on empty/oversized list, missing `itemId`, or all-null fields at any index (message names the offending index); 404 if any `itemId` has no current, non-deleted row (also rolls back the whole batch). `changed_by` is the authenticated user; each successful item appends one `op=update` audit row. |

Service endpoints (not under the inventory base):

| Method | Path                                         | 200 body            | Notes                                                 |
|--------|----------------------------------------------|---------------------|-------------------------------------------------------|
| GET    | `http://hal9000:8080/restdemo/api/health`    | `Health`            | Datasource liveness check. 200 up, 503 if the pool can't give a valid connection in 2s. |
| GET    | `http://hal9000:8080/restdemo/openapi.json`  | OpenAPI 3.0.3 doc   | Hand-maintained static spec served from the WAR root. |

### Response shapes

```json
Product           { "product": "apple",  "quantity": 3, "price": 1.99, "reorderAt": 0 }
ProductCreate     { "product": "apple",  "quantity": 3, "price": 1.99, "reorderAt": 0 }
ProductSnapshot   { "product": "apple",  "quantity": 3, "price": 1.99, "reorderAt": 0, "deleted": false }
Message           { "message": "Product: apple updated" }
Health            { "status": "UP", "db": "UP" }
```

`HistoryResponse`:

```json
{
  "itemId": 120,
  "entries": [
    { "seq": 1, "op": "add",     "at": "2026-11-30T04:01:10.987Z",
                                 "to":   "apple",
                                 "quantity": 5, "price": 1.99, "reorderAt": 0,
                                 "changedBy": "anonymous" },
    { "seq": 2, "op": "update",  "at": "...",
                                 "from": "apple",    "to": "apple_v2",
                                 "quantity": 5, "price": 1.99, "reorderAt": 0,
                                 "changedBy": "anonymous" },
    { "seq": 3, "op": "delete",  "at": "...",
                                 "from": "apple_v2",
                                 "quantity": 5, "price": 1.99, "reorderAt": 0,
                                 "changedBy": "anonymous" },
    { "seq": 4, "op": "restore", "at": "...",
                                 "to":   "apple_v2",
                                 "quantity": 5, "price": 1.99, "reorderAt": 0,
                                 "changedBy": "anonymous" }
  ]
}
```

- `seq` is 1-based within the item.
- `from` is omitted on `add` and `restore`; `to` is omitted on `delete`.
- `at` is `Instant.toString()` (UTC ISO-8601).
- `changedBy` echoes the row's `changed_by`: the authenticated user who
  performed that write. `"anonymous"` only appears for rows written
  before auth was enabled or by pre-existing migration/`dedup` entries.

### Error status codes

| Status | When                                                        |
|--------|-------------------------------------------------------------|
| 400    | Bean Validation failure on `/add` (`"product must not be blank"`, `"quantity must be greater than or equal to 0"`, `"price must be greater than or equal to 0.0"`, `"reorderAt must be greater than or equal to 0"`); resource-level checks on `/update` (`"At least one of product, quantity, price, reorderAt must be supplied"`, `"reorderAt must be >= 0"`); pagination out-of-range (`limit` not in `[1, 1000]`, `offset < 0`) on `/get` and `/low`. |
| 401    | Missing or wrong BASIC credentials on any `/api/inventory/*` call. Enforced by GlassFish before the resource is reached, so the body is GlassFish's HTML error page, not `Message`. |
| 404    | No current row matches the path product; restore target not currently deleted |
| 409    | Unique-violation on insert (duplicate current product). Message is `"resource already exists"`. |
| 500    | Any unmapped `SQLException`                                 |

Validation failures run through `ConstraintViolationExceptionMapper`; SQL
failures through `SqlExceptionMapper`. Both emit `{"message": "..."}`.

## Partial updates

`PUT /update/{product}` accepts any subset of the three fields and
leaves the rest untouched (`COALESCE(?, col)`):

```sh
# qty-only; product name and price unchanged
curl -X PUT -H 'Content-Type: application/json' \
     --data-binary '{"quantity":42}' \
     http://hal9000:8080/restdemo/api/inventory/update/apple

# rename; qty and price carried forward
curl -X PUT -H 'Content-Type: application/json' \
     --data-binary '{"product":"apple_v2"}' \
     http://hal9000:8080/restdemo/api/inventory/update/apple
```

Each call appends one audit row with `op=update`. A qty change followed
by a rename is two history entries, not one.

## Pagination and search

`GET /get` accepts three query parameters:

| Param    | Default | Range    | Effect                                           |
|----------|---------|----------|--------------------------------------------------|
| `q`      | —       | any text | Case-insensitive substring match (`ILIKE`) on `product`. Omitted/empty = no filter. |
| `limit`  | `100`   | `1..1000`| Page size. Out-of-range → 400.                   |
| `offset` | `0`     | `>= 0`   | Rows to skip. Negative → 400.                    |

The response is still a bare JSON array; the full unpaginated count is
returned in the `X-Total-Count` header. The count respects `q` but
ignores `limit`/`offset`, so a client can size pagination from a single
first page.

```sh
# search
curl 'http://hal9000:8080/restdemo/api/inventory/get?q=apple'

# page 1 of 20; total count in the X-Total-Count header
curl -D- 'http://hal9000:8080/restdemo/api/inventory/get?limit=20&offset=0'
```

## Delete / restore semantics

- `DELETE /delete/{p}` inserts an `op=delete` row with `product=NULL`
  and `previous_value=<p>`, carrying forward `quantity` and `price`.
- `POST /restore/{p}` finds the current delete row where
  `is_current AND product IS NULL AND previous_value=<p>` and inserts
  an `op=restore` row that restores the product name and carries
  forward `quantity`/`price` from the delete row.
- Restoring a product that is already current returns **404**, not 409:
  the restore lookup requires `product IS NULL`, so a currently-alive
  row by that name simply does not match. 409 would only fire as a
  unique-index race during the restore insert itself.

## Customer resource

Second domain on the same append-only pattern. Base URL
`http://hal9000:8080/restdemo/api/customer`, protected by the same
BASIC-auth gate (`inventory-user` role) as inventory.

### Data model

Table `"REST".customer`:

| column           | type         | notes                                                               |
|------------------|--------------|---------------------------------------------------------------------|
| `id`             | bigserial PK | row-level ordering                                                  |
| `customer_id`    | bigint       | stable logical identity (`customerId` in JSON)                      |
| `first_name`     | text         | NULL on delete rows                                                 |
| `last_name`      | text         |                                                                     |
| `address`        | text         | optional                                                            |
| `age`            | integer      |                                                                     |
| `previous_value` | text         | JSON snapshot of the prior row on update/delete                     |
| `op`             | text         | `add` \| `update` \| `delete` \| `restore`                          |
| `changed_at`     | timestamptz  | server time of insert                                               |
| `is_current`     | boolean      | TRUE on exactly one row per `customer_id`                           |
| `changed_by`     | text         | authenticated username, same mechanism as inventory                 |
| `username`       | text         | NULL by default; marks the `users.username` that owns this customer. Drives the session-backed `/api/me/customers` view. Carried forward on update/delete/restore so ownership survives versioning. Partial index on `(username) WHERE is_current`. |

Trigger `cust_make_current` mirrors `inv_make_current`: on insert it
assigns `customer_id := id` when NULL, flips any prior `is_current`
row for the same `customer_id` off, and sets the new row current.

Differences from inventory:

- **No unique index on business fields.** Two customers may share
  name/address; identity is the numeric `customer_id` only. There is
  therefore no 409 path on `add`.
- **URL key is `customerId`**, not a business field. All
  `update`/`delete`/`restore`/`history` paths take the numeric id.
- **`previous_value` is a JSON object**
  (`{"first_name":...,"last_name":...,"address":...,"age":...}`), not a
  single string. `/get_deleted` and `/restore` unpack it in SQL via
  `jsonb->>`; no JSON parsing happens in Java.

### Endpoints

| Method | Path                     | Request body         | 200 body                   | Notes                                                                 |
|--------|--------------------------|----------------------|----------------------------|-----------------------------------------------------------------------|
| POST   | `/add`                   | `CustomerCreate`     | `Customer`                 | `firstName`, `lastName`, `age` required; `address` optional; `age` in `[0, 150]`. Returns the generated `customerId`. |
| GET    | `/get`                   | —                    | `[Customer]`               | Current, non-deleted rows; `?q` ILIKEs across `first_name`/`last_name`/`address`; `?limit`/`?offset` as on inventory (same bounds, same `X-Total-Count`). |
| GET    | `/get_deleted`           | —                    | `[CustomerSnapshot]`       | All `is_current` rows; deleted rows reconstruct business fields from `previous_value` with `"deleted": true`. |
| PUT    | `/update/{customerId}`   | `Customer` (partial) | `Message`                  | Any subset of `firstName`, `lastName`, `address`, `age`. Nulls = unchanged. |
| DELETE | `/delete/{customerId}`   | —                    | `Message`                  | Appends `op=delete` with business fields NULL and a JSON snapshot in `previous_value`. |
| POST   | `/restore/{customerId}`  | —                    | `Message`                  | Reinstates the most recent delete row by expanding its JSON snapshot. |
| GET    | `/history/{customerId}`  | —                    | `CustomerHistoryResponse`  | All rows for the customer, in insert order.                           |

Response shapes:

```json
Customer           { "customerId": 42, "firstName": "Alice", "lastName": "Smith",
                     "address": "123 Oak St", "age": 30 }
CustomerCreate     { "firstName": "Alice", "lastName": "Smith",
                     "address": "123 Oak St", "age": 30 }
CustomerSnapshot   { "customerId": 42, "firstName": "Alice", "lastName": "Smith",
                     "address": "123 Oak St", "age": 30, "deleted": false }
```

`CustomerHistoryResponse`:

```json
{
  "customerId": 42,
  "entries": [
    { "seq": 1, "op": "add",    "at": "2026-11-30T21:12:33Z",
                                "firstName": "Alice", "lastName": "Smith",
                                "address": "123 Oak St", "age": 30,
                                "previousValue": null,
                                "changedBy": "alice" },
    { "seq": 2, "op": "update", "at": "...",
                                "firstName": "Alicia", "lastName": "Smith",
                                "address": "123 Oak St", "age": 31,
                                "previousValue": "{\"first_name\":\"Alice\",\"last_name\":\"Smith\",\"address\":\"123 Oak St\",\"age\":30}",
                                "changedBy": "bob" }
  ]
}
```

- `previousValue` is set on `update` and `delete` rows; `null` on `add`
  and `restore`.
- On `delete` rows, the row's business fields are all `null`; the
  pre-delete state lives in `previousValue`.

### Error codes

Same `{"message": "..."}` shape as inventory:

| Status | When                                                                                                 |
|--------|------------------------------------------------------------------------------------------------------|
| 400    | Bean Validation on `/add` (`firstName`/`lastName` blank, `age` null or outside `[0, 150]`); `/update` with no fields, blank `firstName`/`lastName`, or `age` out of range; pagination out-of-range. |
| 401    | Missing or wrong BASIC credentials (same gate as inventory).                                         |
| 404    | No customer with the given `customerId`; `/restore` target is not currently deleted.                 |
| 500    | Unmapped `SQLException`.                                                                             |

## Orders resource

Third domain. Base URL `http://hal9000:8080/restdemo/api/orders`,
protected by the same BASIC-auth gate (`inventory-user` role) as the
other two. **Orders is mutable**: one row per order, with
`date_shipped` and `cancelled` flipped in place rather than appended.
Shipping and cancelling are dedicated state-transition endpoints;
there is no append-only history, no soft-delete, no `/restore`.
Created and maintained by `OrderSchema.java` (`@Singleton @Startup`),
same pattern as `InventorySchema` / `CustomerSchema`.

### Data model

Table `"REST".orders`:

| column          | type           | notes                                                                       |
|-----------------|----------------|-----------------------------------------------------------------------------|
| `id`            | bigserial PK   | surrogate key (`orderId` in JSON)                                           |
| `customer_id`   | bigint NOT NULL| soft FK to `customer.customer_id`; indexed                                  |
| `item_id`       | bigint NOT NULL| soft FK to `inventory.item_id`; indexed                                     |
| `quantity`      | integer NOT NULL | —                                                                         |
| `date_ordered`  | timestamptz NOT NULL DEFAULT `now()` | business field (when the order was placed)        |
| `date_shipped`  | timestamptz (nullable) | set by `/ship/{id}`; NULL while pending or cancelled              |
| `cancelled`     | boolean NOT NULL DEFAULT `false` | flipped by `/cancel/{id}`                               |
| `changed_at`    | timestamptz NOT NULL DEFAULT `now()` | auto-rewritten on every UPDATE by the `orders_touch_changed_at` BEFORE-UPDATE trigger |
| `changed_by`    | text NOT NULL DEFAULT `'anonymous'` | written by app on each write                         |

**Soft FKs, not real ones.** `customer_id` and `item_id` reference the
logical identity columns on the parent tables. Those columns are not
unique (the append-only pattern keeps many rows per logical id), so a
Postgres `FOREIGN KEY` constraint cannot target them. Referential
integrity is the app's responsibility: `/api/orders/add` and
`/api/me/customers/{customerId}/orders` both reject unknown ids with
400 before inserting, delegating the existence check to
`Customers.customerExists` / `Inventory.itemExists` (one place per
table — no duplicated SQL). The MyCustomers path adds an ownership
check (`WHERE username = ?`) on top so 404 covers "not yours."

**Mutable, not append-only.** Updates, ships, and cancels are plain
`UPDATE`s; the BEFORE-UPDATE trigger rewrites `changed_at`, so every
modification is timestamped automatically.

### Endpoints

| Method | Path             | Request body   | 200 body   | Notes                                                                 |
|--------|------------------|----------------|------------|-----------------------------------------------------------------------|
| POST   | `/add`           | `OrderCreate`  | `Order`    | Requires `customerId`, `itemId`, `quantity` — all must be `>= 1`. Soft-FK-validated: 400 `"customerId N does not exist"` / `"itemId N does not exist"` when either does not match a current, non-deleted row (delegates to `Customers.customerExists` / `Inventory.itemExists`, no inline SQL). Returns the generated `orderId` with `dateOrdered=now()`, `dateShipped=null`, `cancelled=false`. |
| GET    | `/get`           | —              | `[Order]`  | List; filters `?customerId`, `?itemId`, `?status=shipped\|pending\|cancelled`; `?limit`/`?offset` with same bounds as inventory; `X-Total-Count` header. |
| GET    | `/get/{id}`      | —              | `Order`    | Single order by `id`. 404 if missing.                                 |
| PUT    | `/update/{id}`   | `OrderUpdate`  | `Message`  | Only `quantity` is updatable. 409 if the order is already shipped or cancelled. |
| DELETE | `/delete/{id}`   | —              | `Message`  | **Hard delete** — row is removed from the table. (Use `/cancel` for the soft equivalent.) |
| POST   | `/ship/{id}`     | —              | `Message`  | Sets `date_shipped = now()`. 409 if already shipped or cancelled.     |
| POST   | `/cancel/{id}`   | —              | `Message`  | Sets `cancelled = true`. 409 if already cancelled or already shipped. |

Status filter mapping:

- `shipped`   → `date_shipped IS NOT NULL AND NOT cancelled`
- `pending`   → `date_shipped IS NULL AND NOT cancelled`
- `cancelled` → `cancelled` (regardless of `date_shipped`)

Response shapes:

```json
Order         { "orderId": 42, "customerId": 27, "itemId": 52, "quantity": 4,
                "dateOrdered": "2026-11-26T02:51:04Z",
                "dateShipped": null,
                "cancelled": false,
                "changedAt": "2026-11-26T02:51:04Z",
                "changedBy": "alice" }
OrderCreate   { "customerId": 27, "itemId": 52, "quantity": 4 }
OrderUpdate   { "quantity": 5 }
```

- Timestamps are `Instant.toString()` (UTC ISO-8601).
- `changedAt` is auto-rewritten on every UPDATE by the
  `orders_touch_changed_at` BEFORE-UPDATE trigger; the app does not
  set it directly.
- `dateShipped` is `null` until `/ship/{id}` fires.

### Error codes

Same `{"message": "..."}` shape as the other resources:

| Status | When                                                                                                    |
|--------|---------------------------------------------------------------------------------------------------------|
| 400    | Bean Validation on `/add` (`customerId`/`itemId`/`quantity` null or `< 1`); soft-FK validation on `/add` (`customerId N does not exist`, `itemId N does not exist` — customerId error fires first when both are missing); `/update` with missing `quantity` or `quantity < 1`; `?status` not one of `shipped`/`pending`/`cancelled`; pagination out-of-range. |
| 401    | Missing or wrong BASIC credentials.                                                                      |
| 404    | No order with the given `id` (on `get/{id}`, `update`, `delete`, `ship`, `cancel`).                      |
| 409    | `/update`, `/ship`, `/cancel` on an order in an incompatible state. Body carries a specific reason, e.g. `"Order 1 already shipped; cannot be shipped"` or `"Order 1 is cancelled; cannot be updated"`. |
| 500    | Unmapped `SQLException`.                                                                                 |

## User resource

Fourth CRUD domain, same append-only pattern as inventory and customer.
Base URL `http://hal9000:8080/restdemo/api/user`, same BASIC-auth gate
(`inventory-user` role) as the others. Backed by the existing
`"REST".users` table (see [Data model](#data-model-3) below). Supporting
record classes live alongside the resource: `User`, `UserCreate`,
`UserUpdate`, `UserSnapshot`, `UserHistoryEntry`, `UserHistoryResponse`.

Passwords are **MD5-hashed by the server** on `add`/`update` (same hash
as the login flow); the API accepts and returns cleartext only on
write — reads never surface the password column.

### Endpoints

| Method | Path                 | Request body       | 200 body              | Notes                                                               |
|--------|----------------------|--------------------|-----------------------|---------------------------------------------------------------------|
| POST   | `/add`               | `UserCreate`       | `User`                | `username`/`password` required and non-blank; `superuser` optional (default `false`). 409 `"username '<name>' already exists"` if the current unique index is already taken. |
| GET    | `/get`               | —                  | `[User]`              | Current, non-deleted rows; `?q` ILIKEs on `username`; `?limit` in `[1, 1000]` (default `100`); `?offset` ≥ 0 (default `0`); `X-Total-Count` header. Password column is never returned. |
| GET    | `/get_deleted`       | —                  | `[UserSnapshot]`      | All `is_current` rows; deleted rows reconstruct `username`/`superuser` from `previous_value` with `"deleted": true`. |
| PUT    | `/update/{userId}`   | `UserUpdate`       | `Message`             | Any subset of `username`, `password`, `superuser`. Nulls = unchanged. 409 on username collision. 404 if no current row. |
| DELETE | `/delete/{userId}`   | —                  | `Message`             | Soft delete — appends `op=delete` with `username`/`password` NULL and a JSON snapshot in `previous_value`. |
| POST   | `/restore/{userId}`  | —                  | `Message`             | Reinstates the most recent delete row by expanding its JSON snapshot. 409 if a current user with that username already exists. |
| GET    | `/history/{userId}`  | —                  | `UserHistoryResponse` | All rows for the user, in insert order; password column is **not** included. |
| POST   | `/password`          | form: `currentPassword`, `newPassword` | `Message` | **Session-only** — rejects BASIC with 401 `"session login required"`. Verifies `currentPassword` against the session user's `users.password` (`password = md5(?)`), appends an `op=update` users row with the new MD5. 400 on blank fields or `currentPassword == newPassword`; 401 `"current password is incorrect"` on mismatch. The partner of `password.html`. |

Response shapes:

```json
User                { "userId": 1, "username": "Steve", "superuser": true }
UserCreate          { "username": "Alice", "password": "s3cret", "superuser": false }
UserUpdate          { "username": null, "password": "new-pw", "superuser": null }
UserSnapshot        { "userId": 1, "username": "Steve", "superuser": true, "deleted": false }
UserHistoryEntry    { "seq": 1, "at": "...", "op": "add", "previousValue": null,
                      "username": "Steve", "superuser": true, "changedBy": "alice" }
```

### Error codes

| Status | When                                                                       |
|--------|----------------------------------------------------------------------------|
| 400    | Bean Validation on `/add` (`username`/`password` blank); `/update` with no fields, blank `username`, blank `password`; pagination out-of-range on `/get`. |
| 401    | Missing or wrong BASIC credentials.                                        |
| 404    | No current row with the given `userId`; `/restore` target not currently deleted. |
| 409    | Username collision on `/add`, `/update`, or `/restore` (partial unique index violated). |
| 500    | Unmapped `SQLException`.                                                   |

### Service layer

`UserResource` and `Customers` each own the SQL for their tables.
Session-backed browser pages hit those resources **directly** via
`ApiAuthFilter`'s session-auth path — no `/api/me/*` detour, no
duplicate SQL. `UserResource` exposes a package-private
`changePassword(username, currentPassword, newPassword)` helper that
`POST /api/user/password` calls under session auth. `Customers`
exposes `addCustomer`, `updateCustomer`, `listCustomers` helpers; the
REST handlers pass `ownerUsername = session user` on session calls and
`null` on BASIC, so the owner-scoping lives in the same query path for
both auth modes.

## Users and session login

A fourth table plus a parallel auth flow. The three CRUD APIs still sit
behind BASIC auth; the new endpoints under `/api/login` and `/api/me/*`
authenticate via an `HttpSession` established by a form POST. They
deliberately live outside the BASIC `<security-constraint>` blocks so a
browser session can drive them without triggering a BASIC prompt.

### Data model

Table `"REST".users` (created by `UserSchema.java`):

| column           | type         | notes                                              |
|------------------|--------------|----------------------------------------------------|
| `id`             | bigserial PK | row-level ordering                                 |
| `user_id`        | bigint       | stable logical identity; trigger sets `user_id := id` on insert when NULL |
| `username`       | text NOT NULL | login name                                        |
| `password`       | text NOT NULL | MD5 hex digest of the cleartext password         |
| `previous_value` | text         | audit column (same shape as inventory/customer)    |
| `op`             | text         | `add` and friends — follows the inventory convention |
| `changed_at`     | timestamptz  | NOT NULL DEFAULT `now()`                           |
| `is_current`     | boolean      | NOT NULL DEFAULT `false`; TRUE on exactly one row per `user_id` |
| `changed_by`     | text         | NOT NULL DEFAULT `'anonymous'`                     |
| `superuser`      | boolean      | NOT NULL DEFAULT FALSE. Added via idempotent `ALTER TABLE ... ADD COLUMN IF NOT EXISTS`. Carried forward on every append-only user row (password changes, etc.) so the current flag survives rotations. |

- **Partial unique index** on `(username) WHERE is_current` — one live
  user per login name.
- **Trigger `users_make_current`** mirrors `inv_make_current` /
  `cust_make_current`: fills in `user_id`, flips the prior current row
  for the same `user_id` off, sets the new row current.
- **Seed**: `Steve` (`password = md5('chicag0')`, `superuser = TRUE`)
  and `Molly` (`password = md5('chicag0')`, `superuser = FALSE`) are
  inserted at schema init unless a current row by that name already
  exists. The seed also includes a one-time idempotent append-only
  "elevation" insert that flips `Steve.superuser` from `FALSE` to
  `TRUE` on upgrade (catches the case where Steve existed before the
  column was added).

`CustomerSchema.java` also seeds 20 random current customers to `Steve`
once (idempotent: wrapped in a PL/pgSQL `DO` block gated on
`NOT EXISTS (… WHERE is_current AND username = 'Steve')`).

### Login endpoint

| Method | Path          | Request body                                     | 200 body                                     |
|--------|---------------|--------------------------------------------------|----------------------------------------------|
| POST   | `/api/login`  | `application/x-www-form-urlencoded`: `username`, `password` | `{"username": "...", "sessionKey": "..."}` |

- Password is MD5'd and compared to the stored hash
  (`password = md5(?)` style).
- On success, any existing session is invalidated, a fresh
  `HttpSession` is created, and two attributes are stored on it:
  `username` (string) and `superuser` (boolean, read from the users
  row). The session id is returned as `sessionKey`. A `JSESSIONID`
  cookie is set with `Path=/restdemo; HttpOnly`.
- 400 if `username` or `password` is missing/blank.
- 401 `{"message":"invalid username or password"}` on any mismatch.

```sh
curl -c cookies.txt -X POST \
     -d 'username=Steve&password=chicag0' \
     http://hal9000:8080/restdemo/api/login
# {"username":"Steve","sessionKey":"<id>"}
```

### Logout endpoint

| Method | Path          | Request body | 200 body                   |
|--------|---------------|--------------|----------------------------|
| POST   | `/api/logout` | —            | `{"message":"logged out"}` |

Invalidates the current `HttpSession` (if any) and returns 200. Idempotent:
calling it without a session still returns 200. The `JSESSIONID` cookie
remains in the browser but points at a now-invalidated session, so the
next `/api/me/*` request returns 401 and `SessionAuthFilter` will
redirect any attempt to reach the gated HTML pages back to `login.html`.

### `/api/me/*` session-backed endpoints

Every endpoint under `/api/me/*` reads the session's `username`
attribute; a missing session → 401 `{"message":"not logged in"}`.
These endpoints are **not** behind BASIC auth. They authenticate via
the `JSESSIONID` cookie that `/api/login` sets, and they filter data
down to what the logged-in user owns.

| Method | Path                                           | Request body     | 200 body        | Notes                                                                 |
|--------|------------------------------------------------|------------------|-----------------|-----------------------------------------------------------------------|
| GET    | `/api/me/customers`                            | —                | `[MyCustomer]`  | The caller's customers. Also emits an `X-Superuser: true\|false` response header, read from the session attribute set at login. Used by `maintenance.html` to decide whether to show the Inventory and Customers tiles. LEFT JOINs orders for per-customer `orderCount`, `pendingCount`, `shippedCount`, and `cancelledCount` (computed with `COUNT(...) FILTER (...)`; the three filtered counts partition `orderCount`). Ordered by `last_name, first_name, customer_id`. `X-Logged-In-As` response header. |
| GET    | `/api/me/customers/{customerId}/orders`        | —                | `[MyOrder]`     | Ownership-checked. LEFT JOINs `inventory` for `itemName` and `inStock` (both NULL if the item has been deleted; `inStock` is the current inventory quantity otherwise). `X-Customer-Name` response header carries `"<first> <last>"`. 404 if the customer is not the caller's. |
| GET    | `/api/me/items`                                | —                | `[MyItem]`      | All current, non-deleted inventory rows, ordered by `product`. Optional `?limit` (`[1, 1000]`) and `?offset` (`>= 0`) query parameters page the result; the unpaginated count is returned in the `X-Total-Count` header. Used by `new-order.html` (unpaginated) and `inventory.html` (20/page). |
| PUT    | `/api/me/items/{itemId}/quantity`              | form: `quantity` | `Message`       | Session-gated, **superuser-gated**. 403 `"superuser privilege required"` for non-superusers. Appends an `op=update` inventory row with the new `quantity` (product/price/`reorder_at` carried forward, `changed_by = session user`); the `inv_make_current` trigger flips `is_current`. 400 on `quantity < 0` or missing; 404 if no current, non-deleted row matches `itemId`. |
| PUT    | `/api/me/items/{itemId}/reorder_at`            | form: `reorderAt`| `Message`       | Session-gated, **superuser-gated**. 403 `"superuser privilege required"` for non-superusers. Appends an `op=update` inventory row with the new `reorder_at` (product/quantity/price carried forward, `changed_by = session user`); the `inv_make_current` trigger flips `is_current`. Passing `0` disables the low-stock alert for that row. 400 on `reorderAt < 0` or missing; 404 if no current, non-deleted row matches `itemId`. Called from the Reorder-at column editor in `inventory.html`. |
| POST   | `/api/me/items/{itemId}/receive`               | form: `delta`    | `Message`       | Session-gated, **superuser-gated**. Transactional replenish: locks the current inventory row (`SELECT ... FOR UPDATE`), reads `product`/`quantity`/`reorder_at`, appends an `op=receive` row with `quantity + delta` (product/price/`reorder_at` carried forward, `changed_by = session user`). On commit, if the receive crossed the reorder-at threshold upward (`reorder_at > 0 AND preStock <= reorder_at AND postStock > reorder_at`), fires a `Restocked` email as the symmetric counterpart to the low-stock alert on ship. 400 on `delta < 1` or missing; 404 if no current, non-deleted row matches `itemId`. Called from the **Receive** column in `inventory.html`. |
| POST   | `/api/me/customers/{customerId}/orders`        | form: `itemId`, `quantity` | `Message` | Owner-gated order create. 400 if `itemId`/`quantity < 1` or the item does not exist; 404 if the customer is not yours. `changed_by` = session username. Response is `Message` carrying the new order id (`"Order N created"`). |
| PUT    | `/api/me/orders/{orderId}/quantity`            | form: `quantity` | `Message`       | 400 if `quantity < 1`. Owner-gated; 404 if the order's customer is not yours, 409 if it is already shipped or cancelled. |
| POST   | `/api/me/orders/{orderId}/ship`                | optional `?shipQuantity=N`, optional `?balanceAsNewOrder=true` | `Message`       | Transactional. Owner-gated. Verifies the order is pending, locks the order and the current inventory row, decrements inventory by the ship quantity (appends an `op=update` inventory row carrying product/price forward), then flips `date_shipped = now()`. Without `shipQuantity`: ships the full order quantity. Returns 409 `ShipConflict` `{"message","available","ordered"}` if stock is 0, less than the ordered quantity, or if the inventory item has been deleted — the caller can retry with `?shipQuantity=N` ≤ `available`. With `shipQuantity`: also updates `orders.quantity` to `N` before shipping. If `balanceAsNewOrder=true` is also set and `N < orderQty`, inserts a new pending orders row (same `customer_id`, `item_id`, `quantity = orderQty - N`, `changed_by = session user`) inside the same transaction and appends `"; balance of K queued as order M"` to the response message. 400 if `shipQuantity < 1` or `shipQuantity > orderQty`; 404 if not yours; 409 if already shipped/cancelled. |
| POST   | `/api/me/orders/{orderId}/cancel`              | —                | `Message`       | Flips `cancelled = TRUE`. Owner-gated; 404 / 409 as above.            |
| POST   | `/api/me/orders/{orderId}/uncancel`            | —                | `Message`       | Flips `cancelled = FALSE`. Owner-gated; 404 if not yours, 409 `"order N is not cancelled"` if the order is already pending or shipped. |

Customer and password flows on the pages no longer live under `/api/me/*`:
pages now call `/api/customer/add`, `/api/customer/get`,
`/api/customer/update/{id}`, and `/api/user/password` directly (see
[Authentication](#authentication) for how session auth reaches those
paths through `ApiAuthFilter`).

Response shapes:

```json
MyCustomer    { "customerId": 4, "firstName": "Richard", "lastName": "Taylor",
                "orderCount": 3, "pendingCount": 2, "shippedCount": 1,
                "cancelledCount": 0 }
MyCustomerDetails { "customerId": 4, "firstName": "Richard", "lastName": "Taylor",
                    "address": "123 Oak St", "age": 42 }
MyOrder       { "orderId": 12, "itemId": 138, "itemName": "2x6x8 SPF",
                "quantity": 7, "inStock": 23,
                "dateOrdered": "2026-11-21T02:51:04Z",
                "dateShipped": "2026-11-24T02:51:04Z",
                "cancelled": false }
MyItem        { "itemId": 162, "product": "100ft Garden Hose",
                "quantity": 46, "price": 44.99, "reorderAt": 10 }
ShipConflict  { "message": "only 3 100ft Garden Hose in inventory (ordered 10)",
                "available": 3, "ordered": 10 }
```

- `itemName` is `null` when the referenced inventory item has been
  deleted (no current, non-NULL `product` row).
- Quantity-update, cancel, and uncancel all use a single ownership-gated
  SQL `UPDATE` with a subquery
  `WHERE customer_id IN (SELECT ... WHERE username = ?)`. On zero rows
  updated a follow-up query distinguishes 404 (not owned / not found)
  from 409 (wrong state).
- `/ship` is the exception: it runs in a `setAutoCommit(false)`
  transaction, taking `SELECT ... FOR UPDATE` locks on both the order
  row and the current inventory row before deciding. This serializes
  concurrent ships against the same item so the inventory decrement
  can't race, and keeps order-state and inventory-state writes atomic.
  The inventory decrement is an `INSERT ... SELECT` that appends a
  new `op=update` row (`quantity - shipQty`, product/price carried
  forward); the `inv_make_current` trigger flips `is_current`.

### Web UI

Nine static pages served from the WAR root. `login.html` is open;
`landing.html`, `customer-orders.html`, `new-order.html`,
`add-customer.html`, `maintenance.html`, `password.html`,
`inventory.html`, and `customers.html` are server-side gated by
`SessionAuthFilter` — any request without a `JSESSIONID`-backed session
returns `302 → login.html` before the file is served. The pages additionally handle a 401 from `/api/me/*`
in-browser by setting `window.location.href = 'login.html'`, which
covers the case where the session expires mid-page.

| URL                                                  | Purpose                                                              |
|------------------------------------------------------|----------------------------------------------------------------------|
| `http://hal9000:8080/restdemo/login.html`            | UserName / Password form. POSTs form-encoded to `/api/login`. Redirects to `landing.html` on success. |
| `http://hal9000:8080/restdemo/landing.html`          | Session user's customer list. Just above the table: three client-side checkboxes — **pending orders**, **shipped orders**, and **cancelled orders**, all checked by default. Checkbox state is persisted in `localStorage` under the key `landing.filters` (JSON `{pending,shipped,cancelled}`) so the choice survives navigation to `customer-orders.html` / `new-order.html` and back, and across tab reloads. The logout button clears `landing.filters` before redirecting, so a subsequent login starts fresh. Every customer stays visible regardless of checkbox state. The checkboxes do two things: (1) toggle which count fragment appears in each row's Orders cell — each of `N pending`, `M shipped`, `K cancelled` is included only when its checkbox is checked AND its count is `> 0` (so zero-count fragments never render, and a customer with only shipped orders reads `View orders — 3 shipped`); when nothing qualifies, the cell shows just the `View orders` link (or `No orders` for `orderCount == 0`); (2) rows that match any checked box — i.e. `(pending checked AND pendingCount > 0) OR (shipped checked AND shippedCount > 0) OR (cancelled checked AND cancelledCount > 0)` — get a yellow background (`#fef9c3`, hover `#fef08a`) to call them out. Columns: **Name** in `Lastname, Firstname` format; **Orders** — a `View orders` link to `customer-orders.html?customerId=X` followed by `— P pending, S shipped, K cancelled` where each fragment is included only when its checkbox is checked AND its count is `> 0`; a customer with `orderCount == 0` shows a muted `No orders`; **Actions** — a per-row **New order** button linking to `new-order.html?customerId=X`. Just below the customer count line sits a green **Add New Customer** button that navigates to `add-customer.html`. Bottom row: **Log out** POSTs to `/api/logout` and navigates to `login.html` (navigates even if the POST fails, so a broken network still gets the user out); **Maintenance** navigates to `maintenance.html`. |
| `http://hal9000:8080/restdemo/maintenance.html`      | Menu of maintenance tools. **Change password** is visible to every session user. **Inventory** and **Customers** tiles are rendered only when the `X-Superuser` header on `/api/me/customers` is `true`; non-superusers (e.g. Molly) see a small note "Inventory and Customer maintenance require superuser access." If the URL contains `?denied=1`, a yellow banner explains that the user was redirected back here from a superuser-only page. **← Back to My Customers** returns to `landing.html`. |
| `http://hal9000:8080/restdemo/password.html`         | Change-password form. Three password inputs (**current**, **new**, **confirm new**); the UI rejects mismatched confirmations and new=current client-side, then POSTs form-encoded to `/api/user/password`. Success message is inline; 401 messages that indicate a lost session (`"not logged in"`, `"authentication required"`, `"session login required"`) redirect to `login.html`; other 401s (wrong current password) render inline. Includes a **← Back to Maintenance** button. |
| `http://hal9000:8080/restdemo/customers.html`        | Superuser-only; non-superusers landing here (via direct URL) are redirected to `maintenance.html?denied=1`. Paginated customer-maintenance view, 20 rows per page, scoped to the session user's customers. Columns: **ID**, **First name**, **Last name**, **Address**, **Age** — every non-ID cell is clickable and opens a `prompt()` to edit that single field. Client-side guards: blank `firstName`/`lastName` rejected, `age` must be integer in `[0, 150]`. Fetches `GET /api/customer/get?limit=20&offset=N` (session-auth → owner-scoped); saves via `PUT /api/customer/update/{id}` with the edited field as JSON. Success message shown inline; the page reloads so the new value appears. Empty `address` cells display a muted `add address` hint. Pager mirrors `inventory.html` (Prev / Next / `page X of Y`). Includes a **← Back to Maintenance** button. |
| `http://hal9000:8080/restdemo/inventory.html`        | Superuser-only; non-superusers are redirected to `maintenance.html?denied=1`. Paginated inventory view, 20 rows per page. Columns: **Product**, **Price**, **Quantity** (clickable → `prompt()` to edit the absolute value; PUTs to `/api/me/items/{id}/quantity`), **Reorder at** (clickable → `prompt()` to edit; PUTs to `/api/me/items/{id}/reorder_at`; `0` disables the alert and renders as a muted `—`), **Receive** (per-row `+ receive` link → `prompt()` for a positive-integer delta; POSTs form-encoded `delta=N` to `/api/me/items/{id}/receive`; appends an `op=receive` audit row and fires the Restocked email only on upward threshold crossings — see the endpoint row above). Rows where `reorder_at > 0 AND quantity <= reorder_at` get a red tint, bold quantity, and a per-page "N low-stock items on this page" legend. Pager with **← Prev** / **Next →** and a `page X of Y` indicator; counts line reads `N items; showing from–to`. Fetches use `cache: 'no-store'` so updates on other tabs are visible on reload. 401 redirects to `login.html`; validation errors (`quantity must be >= 0`, `reorderAt must be >= 0`, `Delta must be a positive integer`) render inline. Includes a **← Back to Maintenance** button. |
| `http://hal9000:8080/restdemo/customer-orders.html`  | `?customerId=X`. Title is driven by `X-Customer-Name`. Columns: Order ID, Item (name), Qty (clickable → `prompt()` to edit; followed by a muted `(N in stock)` hint — or `(item deleted)` when `inStock == null`), Ordered, Shipped, Status, actions. Pending rows: **Ship** + **Cancel**. Cancelled rows: **Uncancel**. Shipped rows: disabled Cancel. **Ship** confirms, calls `/api/me/orders/{id}/ship`; on a 409 `ShipConflict` with `available > 0` prompts "Only N in inventory (ordered M). Ship N now and queue a new pending order for the remaining K?" and retries with `?shipQuantity=N&balanceAsNewOrder=true` so the balance survives as its own pending order. On the partial-ship success path the response message is alerted and the page is hard-refreshed (`window.location.reload()`) so the new pending order is visible in the default "pending only" view. On `available == 0` alerts "Cannot ship… none in inventory." Defaults to **pending only**; the full result set is kept client-side and re-rendered. Count line reads `N pending (M cancelled or shipped)` — the "M" count is all non-pending rows (shipped + cancelled). Bottom row: **← Back to My Customers** and a toggle button — **Show all orders (M cancelled or shipped)** (reveals shipped + cancelled rows) which flips to **Show pending only** when expanded. The toggle hides itself when there are no non-pending rows to reveal. |
| `http://hal9000:8080/restdemo/new-order.html`        | `?customerId=X`. Title is driven by `X-Customer-Name`. Item `<select>` populated from `/api/me/items` (`product ($price, N in stock)`), quantity input capped at the selected item's current stock (`<input max=N>`, re-synced on every dropdown change; stale values clamp down), **Create order** submit (disabled with "Selected item is out of stock." when stock is 0), and a **← Back to My Customers** button. The `/api/me/items` fetch uses `cache: 'no-store'` so each landing re-reads current stock. On success, redirects back to `landing.html`. The cap is UI-only — `/api/me/customers/{customerId}/orders` does not reject `quantity > stock`. |
| `http://hal9000:8080/restdemo/add-customer.html`     | New-customer form linked from the **Add New Customer** button on `landing.html`. Fields: **First name**, **Last name**, **Address** (optional), **Age**. Client-side guards: `firstName`/`lastName` non-blank, `age` integer in `[0, 150]`. POSTs JSON to `/api/customer/add` (session-auth → `Customers.add` auto-sets `username = session user` and `changed_by = session user`); on 401 redirects to `login.html`; on other errors shows `data.message` inline. On success redirects to `landing.html` so the new row is visible. |

## Shipped-order email

After a successful `/api/me/orders/{id}/ship` commit, `MyCustomers`
calls `Shipped.sendShippedEmail(customerName, itemName, itemId,
shippedQuantity, orderedQuantity, balanceOrderId, shippedAt)` (an
`@Asynchronous @Stateless` EJB) which composes a plain-text
`MimeMessage` and sends it to **swatson1000000@gmail.com**. When
`shippedQuantity < orderedQuantity` the subject is prefixed with
`Partial ` and the body adds a line noting the balance still owed
("… will be shipped when the item is replenished"), including the
new balance order id when one was created. The send is
fire-and-forget — any `MessagingException` (bad credentials, DNS,
timeout) is logged at `WARNING` and does not affect the shipped
response the caller sees.

## Restocked email

The upward-crossing counterpart to the low-stock email. After a
successful `/api/me/items/{itemId}/receive` commit, `MyCustomers`
compares the pre-receive stock (captured under `SELECT ... FOR UPDATE`)
to the post-receive value; if the receive crossed the threshold —
`reorder_at > 0 AND preStock <= reorder_at AND postStock > reorder_at`
— it calls `Restocked.sendRestockedEmail(itemName, itemId, newQuantity,
threshold, triggeredBy, at)` (an `@Asynchronous @Stateless` EJB) which
sends a plain-text alert through the same `mail/restdemo` resource.
Subject: `Restocked: <item> (#<id>) - <N> on hand (threshold <T>)`.
Only the receive that first re-crosses the threshold fires; subsequent
deliveries past that stay silent until a sell-down crosses back
downward.

## Low-stock email

Same ship path, right after the shipped-order send. `MyCustomers`
compares the pre-ship stock (captured under `SELECT ... FOR UPDATE`
alongside `product` and `reorder_at`) to the post-ship value; if the
ship crossed the reorder-at threshold — `reorder_at > 0 AND preStock >
reorder_at AND postStock <= reorder_at` — it calls
`LowStock.sendLowStockEmail(itemName, itemId, newQuantity, threshold,
triggeredBy, at)` (another `@Asynchronous @Stateless` EJB) which sends
a plain-text alert to the same address through the same `mail/restdemo`
resource. Subject: `Low stock: <item> (#<id>) - <N> remaining (threshold
<T>)`. Only the crossing ship fires an email — subsequent ships that
leave stock at or below threshold stay silent until a replenish lifts
it back above, which keeps the inbox usable during a sell-down. Admin
quantity edits via `/api/me/items/{id}/quantity` are intentionally not
covered; the superuser setting the value already sees the red row.
Send is fire-and-forget (same `MessagingException` → `WARNING`
pattern as the shipped email).

Mail goes out through a GlassFish JNDI `mail-resource` named
`mail/restdemo`:

```sh
GF=/usr/local/glassfish8/glassfish/bin/asadmin

$GF create-mail-resource \
    --mailhost smtp.gmail.com \
    --mailuser swatson1000000@gmail.com \
    --fromaddress swatson1000000@gmail.com \
    --storeprotocol imap \
    --transprotocol smtp \
    --property mail.smtp.port=587:mail.smtp.auth=true:mail.smtp.starttls.enable=true:mail.smtp.ssl.trust=smtp.gmail.com \
    mail/restdemo

# Store the Gmail app password (16 lowercase chars, no spaces). The
# name has dots so each must be backslash-escaped for asadmin set.
$GF set 'resources.mail-resource.mail/restdemo.property.mail\.password=<16-char-app-pw>'
```

The resource ends up in `domain.xml`; `Shipped` injects it via
`@Resource(lookup = "mail/restdemo") Session`, then pulls
`mail.user` / `mail.password` from `session.getProperties()` and
passes them to `Transport.connect(user, password)` — needed because
GlassFish does not configure an `Authenticator` on the session.

A regular Gmail password returns `534 5.7.9 Application-specific
password required`; you must generate a 16-char app password at
<https://myaccount.google.com/apppasswords> and store it via the
`asadmin set` above.

## Deployment

- GlassFish 8 at `/usr/local/glassfish8` (domain `domain1`). Systemd
  unit in `ops/glassfish.service`.
- Postgres 19 on `deepthought:5432` (ported over from hal9000 Postgres 17
  on 2026-12-02). Database `STEVE` (uppercase, case sensitive); schema
  `"REST"`; role `Steve` (quoted, capital S) owns both. The GlassFish
  JDBC pool `steve-pool` (resource `jdbc/steve`) reaches it over the
  LAN via a firewalld rich rule allowing `192.168.1.0/24` to 5432/tcp.
- Both services are enabled; manual control: `systemctl
  {start,stop,restart} glassfish` on hal9000, `systemctl
  {start,stop,restart} postgresql-19` on deepthought.
- Liveness check:
  `curl -sI https://swatson-home.duckdns.org/restdemo/api/health`
  (HTTP/2 200 with a trusted cert chain). Internally:
  `curl --cacert /etc/pki/tls/certs/ca-bundle.crt --resolve swatson-home.duckdns.org:8181:127.0.0.1 https://swatson-home.duckdns.org:8181/restdemo/api/health`
  returns `{"status":"UP","db":"UP"}`.
- API spec:
  `curl https://swatson-home.duckdns.org/restdemo/openapi.json` (static,
  hand-maintained; update it when adding or changing endpoints).

## Continuous integration

`.github/workflows/ci.yml` runs on every push and PR to `main`:
`actions/setup-java@v4` (Temurin 17, Maven cache) → `mvn -B -ntp package`.
Package (not `verify`) is used because the `exec-maven-plugin` deploy is
bound to the `integration-test` phase and needs a running GlassFish, which
the GitHub runner doesn't have. The surefire phase still runs, so all
JUnit tests execute on every push.

Two deprecation warnings currently fire (non-fatal): `actions/checkout@v4`
and `actions/setup-java@v4` target Node.js 20 and are auto-forced to
Node 24, and `setup-java@v4` is superseded by `@v5`. Bump when convenient.

## Public HTTPS

Public hostname `swatson-home.duckdns.org` resolves to the home WAN IP
(DuckDNS dynamic DNS). The router forwards WAN:443 → hal9000:8181, which
is GlassFish's `http-listener-2` (TLS). Only :443 is forwarded; HTTP
isn't reachable from outside the LAN.

The TLS cert is from Let's Encrypt, issued via DNS-01 against DuckDNS
using [acme.sh](https://github.com/acmesh-official/acme.sh) (installed
to `~/.acme.sh` for user `swatson`). It lives in GlassFish's PKCS12
keystore under alias `s1as`:

- Keystore: `/usr/local/glassfish8/glassfish/domains/domain1/config/keystore.p12` (store password `changeit`)
- Cert working copy: `~/.acme.sh/swatson-home.duckdns.org_ecc/`

Renewal: `acme.sh`'s own cron
(`30 4,10,16,22 * * *`) renews the cert as it approaches expiry, then
invokes `~/.acme.sh/glassfish-deploy.sh` which rebuilds the PKCS12,
reimports the `s1as` alias, and `sudo systemctl restart glassfish`.
The deploy script requires passwordless `sudo` for `systemctl restart`.
To force a run now:

```sh
~/.acme.sh/acme.sh --renew -d swatson-home.duckdns.org --ecc --force
```

To re-issue from scratch (needs the DuckDNS token):

```sh
export DuckDNS_Token='...'   # from duckdns.org
~/.acme.sh/acme.sh --issue --dns dns_duckdns -d swatson-home.duckdns.org --server letsencrypt
~/.acme.sh/acme.sh --install-cert -d swatson-home.duckdns.org --ecc \
    --reloadcmd ~/.acme.sh/glassfish-deploy.sh
```

`web.xml` marks `/*` plus each of the three API URL patterns as
`CONFIDENTIAL`, so plaintext requests get a `302` to the matching
HTTPS URL. GlassFish's `http-listener-1` is configured with
`redirect-port=8181` so the 302 points at the TLS listener. The
JSESSIONID cookie carries `Secure; HttpOnly`.

## Authentication

`/api/inventory/*` and `/api/orders/*` are protected by **BASIC auth**
against GlassFish's built-in **file realm**, under the `inventory-user`
role. `/api/customer/*` and `/api/user/*` are instead gated by
`ApiAuthFilter`, which accepts either a session (set by `/api/login`)
or BASIC (replayed via `HttpServletRequest.login()`). Config:

- `src/main/webapp/WEB-INF/web.xml` declares two `<security-constraint>`
  blocks (one for `/api/inventory/*`, one for `/api/orders/*`) sharing
  the `inventory-user` role, plus the BASIC login config pointing at
  the `file` realm (the login-config is global, so `request.login()`
  from `ApiAuthFilter` picks up the same realm for the customer/user
  endpoints).
- `src/main/java/com/stack/restdemo/ApiAuthFilter.java` owns the
  dual-auth check for `/api/customer/*` and `/api/user/*`. It sets a
  request attribute `auth.source=session|basic` which the resource
  classes read to decide whether to apply owner scoping. A fresh BASIC
  credential is validated against the file realm via `request.login()`
  so the inventory-user role check still fires at the container level.
- `src/main/webapp/WEB-INF/glassfish-web.xml` maps file-realm group
  `inventory` to the `inventory-user` role.
- `Inventory.java`, `Customers.java`, and `Orders.java` each inject
  `@Context SecurityContext` and write `getUserPrincipal().getName()`
  into `changed_by` on every write.

Open endpoints (no constraint): `/api/health`, `/openapi.json`,
`/api/login`, `/api/logout`, everything under `/api/me/*`, and the three
HTML pages.
The `/api/me/*` endpoints perform their own session-based auth check
in-code (reject on missing `HttpSession` attribute `username`); see
[Users and session login](#users-and-session-login). Add further
BASIC-auth gates by extending the `<security-constraint>` blocks.

### Managing users

Users live in the `file` realm. Create/update/list/delete via `asadmin`:

```sh
GF=/usr/local/glassfish8/glassfish/bin/asadmin

# Create or rotate alice's password (user in group 'inventory',
# which maps to role inventory-user). Use update-file-user when the
# user already exists; create-file-user otherwise.
PW=$(mktemp); trap "rm -f $PW" EXIT
read -rsp 'new password: ' NEW; echo "AS_ADMIN_USERPASSWORD=$NEW" > "$PW"
$GF --passwordfile "$PW" update-file-user --groups inventory alice

$GF list-file-users                          # all users in the file realm
$GF list-file-groups --name alice            # groups alice is in
$GF delete-file-user alice                   # remove
```

The running server has `alice` and `bob` in group `inventory`. The
passwords are **not** published in this README — they were rotated to
random strings when the site was exposed to the public internet. The
current values are in `/home/swatson/credentials-rotated-*.txt` on
hal9000 (mode 0600). Rotate them again any time with the
`update-file-user` snippet above.

### Calling an authed endpoint

Replace `<alice-pw>` / `<bob-pw>` below with the current passwords.

```sh
# Succeeds: alice has role inventory-user
curl -u alice:<alice-pw> https://swatson-home.duckdns.org/restdemo/api/inventory/get

# 401: no credentials
curl -i https://swatson-home.duckdns.org/restdemo/api/inventory/get

# 401: wrong password
curl -i -u alice:wrong-pw https://swatson-home.duckdns.org/restdemo/api/inventory/get

# The authenticated user is recorded in changed_by on each insert:
curl -u bob:<bob-pw> -X POST -H 'Content-Type: application/json' \
     -d '{"product":"widget","quantity":5,"price":2.50}' \
     https://swatson-home.duckdns.org/restdemo/api/inventory/add
curl -u alice:<alice-pw> \
     https://swatson-home.duckdns.org/restdemo/api/inventory/history/widget
# .entries[0].changedBy == "bob"
```

Plaintext calls to `http://hal9000:8080/restdemo/api/inventory/*` 302
to the HTTPS URL **before** the BASIC challenge, so credentials aren't
accepted over the HTTP listener.

## Regression tests

Two curl-driven end-to-end suites live alongside the Maven unit tests.

### `session_regression.sh`

Covers the session-backed endpoints: `/api/login`, `/api/me/password`
(happy path + wrong-current + blank + same-as-current + unauth +
post-change roll-back), the `MyOrder.inStock` field on
`/api/me/customers/{id}/orders`, `/api/me/orders/{id}/ship?shipQuantity=N&balanceAsNewOrder=true`
(message + DB assertions on both the original shipped row and the new
pending balance row), and `/api/me/items/{id}/receive` — validation
(`delta=0`, `delta=-1`, unknown item), happy 200 with post-receive
quantity, the `op='receive'` audit row visible via
`/api/inventory/history`, plus a **Restocked email crossing check**:
the script primes stock to the threshold, receives across it, and
`grep`s `server.log` for `Restocked email sent for item ... #<id>`;
a second (above-threshold) receive must not re-fire. The log grep
SKIPs gracefully when `LOGFILE` is not readable (remote runs).

```sh
./session_regression.sh                                    # default: hal9000, Steve/Chicag0
SESSION_USER=Steve SESSION_PASS=Chicag0 ./session_regression.sh
BASE=http://localhost:8080/restdemo ./session_regression.sh
```

Env vars: `BASE` (default `http://hal9000:8080/restdemo`),
`SESSION_USER` (default `Steve`), `PASS` (default `Chicag0`),
`NEW_PASS` (default `sess-regression-pw-1` — a throwaway password the
script rotates to and back from), `LOGFILE` (default
`/usr/local/glassfish8/glassfish/domains/domain1/logs/server.log`;
set to an unreadable path to SKIP the Restocked log checks when
running remote). `SESSION_USER` is deliberately named to avoid
clashing with the shell's built-in `$USER`. Requires `curl` and `jq`.
The script leaves no persistent DB state: it rolls the password back,
cancels the balance order it creates, and restores the receive-test
item to its original quantity.

### `inventory_regression.sh`

`inventory_regression.sh` is a curl-driven end-to-end suite that covers
both resources. Output is grouped under `=== Inventory tests ===` and
`=== Customer tests ===` banners so the two suites are visibly
separated in the log. The pass/fail totals are combined at the end and
the script exits non-zero if any check failed.

**Inventory**: every endpoint, partial-update carry-forward, pagination
and search on `/get` (including `X-Total-Count` and 400 edge cases),
history ordering/`seq` numbering, the restore chain, bean-validation
failures on `/add` (missing/empty name, negative quantity, negative
price), the `/health` and `/openapi.json` endpoints, auth sanity (401
unauth, 401 wrong password, `$AUTH` valid), `changedBy` recording on
every audit row, two-identity `changedBy` differentiation (`alice` add
then `bob` update → both names appear in the right rows), and a small
parallel-update section that pins the append-only behavior under race
conditions.

**Customer**: `add`/`get`/update/delete/get_deleted/restore/history
coverage keyed by `customerId`, partial-update carry-forward on
`firstName`/`age`/`address`, history `seq` and op-chain checks,
bean-validation on `/add` (blank `firstName`/`lastName`, missing or
out-of-range `age`), `/update` no-fields and range checks, 404s for
missing `customerId` on `update`/`delete`/`history`/`restore`,
pagination and search on `/get`, and auth sanity against the customer
base.

The hard-coded defaults in `inventory_regression.sh` (plaintext
`BASE=http://hal9000:8080/...` and the pre-rotation `alice-pw-1` /
`bob-pw-1`) no longer work after TLS was enabled and passwords were
rotated. Override `BASE` and `AUTH` every run:

```sh
BASE=https://swatson-home.duckdns.org/restdemo/api/inventory \
AUTH=alice:<alice-pw> AUTH_ALT=bob:<bob-pw> \
  ./inventory_regression.sh

BASE=https://swatson-home.duckdns.org/restdemo/api/inventory \
AUTH=alice:<alice-pw> AUTH_ALT=bob:<bob-pw> \
  ./inventory_regression.sh --clean       # TRUNCATE first
```

Env vars:

| Var          | Script default (stale)                              | Purpose                                         |
|--------------|-----------------------------------------------------|-------------------------------------------------|
| `BASE`       | `http://hal9000:8080/restdemo/api/inventory`        | Inventory base URL. Override to the HTTPS URL.  |
| `AUTH`       | `alice:alice-pw-1`                                  | BASIC credentials for every inventory call. Override with the current password. |
| `AUTH_ALT`   | `bob:bob-pw-1`                                      | Second identity used by the two-user `changedBy` test. Override with the current password. |
| `PGHOST`, `PGUSER`, `PGDATABASE`, `PGPASSWORD`, `PSQL` | deepthought/Steve/STEVE/... | Only read when `--clean` is passed.             |

Requires `curl` and `jq`. `--clean` additionally needs `psql` with
`PGPASSWORD` set (or an entry in `~/.pgpass`).

The suite prints one line per check (`PASS`/`FAIL`, status, and a
copy-pasteable curl command), and exits non-zero if any check failed.
