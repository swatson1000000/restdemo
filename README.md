# restdemo

A JAX-RS CRUD service backed by Postgres. Three REST resources:
**inventory** (products) and **customer** (people) use an append-only
history pattern; **orders** (linking customers to inventory items) is
mutable with audit columns and state-transition endpoints. A fourth
table, **users**, drives a parallel form-based login flow and a small
web UI. Deployed to GlassFish 8 on `hal9000:8080`; all data lives in
schema `"STEVE"` on Postgres 17.

Base URLs:

- `http://hal9000:8080/restdemo/api/inventory`
- `http://hal9000:8080/restdemo/api/customer`
- `http://hal9000:8080/restdemo/api/orders`
- `http://hal9000:8080/restdemo/api/login`, `/api/logout`, and `/api/me/*` — session-backed
- `http://hal9000:8080/restdemo/{login,landing,customer-orders,new-order}.html` — web UI

The three CRUD APIs require **BASIC auth** against GlassFish's file realm
(role `inventory-user`). `/api/health`, `/openapi.json`, the login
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

Table `"STEVE".inventory`:

| column           | type          | notes                                      |
|------------------|---------------|--------------------------------------------|
| `id`             | bigserial PK  | row-level ordering                         |
| `item_id`        | bigint        | stable identity of a logical product       |
| `product`        | text          | current name (NULL on delete rows)         |
| `previous_value` | text          | previous name (on update/delete/restore)   |
| `op`             | text          | `add` \| `update` \| `delete` \| `restore` |
| `changed_at`     | timestamptz   | server time of insert                      |
| `is_current`     | boolean       | TRUE on exactly one row per `item_id`      |
| `quantity`       | integer       | NOT NULL DEFAULT 0                         |
| `price`          | numeric(10,2) | NOT NULL DEFAULT 0                         |
| `changed_by`     | text          | NOT NULL DEFAULT `'anonymous'`; filled from `SecurityContext.getUserPrincipal()` on each insert. With auth enabled this is the authenticated username (`alice`, `bob`, ...). |

Schema-level invariants:

- **Partial unique index** on `(product) WHERE is_current AND product IS NOT NULL`.
  No two current rows can share a product name. Violation returns
  SQLSTATE 23505 → HTTP 409.
- **Trigger `inv_make_current`** fires on insert: sets the new row's
  `is_current` to TRUE and flips the previous current row for the same
  `item_id` to FALSE. The audit trail is therefore one `item_id` chain
  with exactly one `is_current=TRUE` row.

Renames keep the same `item_id`; `item_id` is only allocated on `add`.
`GET /history` resolves the `item_id` for a given name via
`product=? OR previous_value=?` (most recent match), so history is
reachable from both the old and new name after a rename.

## Endpoints

All requests and responses are `application/json`. Error responses have
the shape `{"message": "..."}`.

| Method | Path                 | Request body        | 200 body            | Notes                                                     |
|--------|----------------------|---------------------|---------------------|-----------------------------------------------------------|
| POST   | `/add`               | `Product`           | `Product` echo      | `quantity`/`price` default to 0.                          |
| GET    | `/get`               | —                   | `[Product]`         | Current, non-deleted rows, ordered by `item_id`.          |
| GET    | `/get_deleted`       | —                   | `[ProductSnapshot]` | All `is_current` rows; deleted rows surface `previous_value` as `product` with `"deleted": true`. |
| PUT    | `/update/{product}`  | `Product` (partial) | `Message`           | `COALESCE(?, col)`: nulls = unchanged.                    |
| DELETE | `/delete/{product}`  | —                   | `Message`           | Appends an `op=delete` row with `product=NULL`, carrying forward `quantity`/`price`. |
| POST   | `/restore/{product}` | —                   | `Message`           | Finds the deleted row for `product` and reinstates it; carries forward `quantity`/`price` from the delete row. |
| GET    | `/history/{product}` | —                   | `HistoryResponse`   | All rows for the resolved `item_id`, in insert order.     |

Service endpoints (not under the inventory base):

| Method | Path                                         | 200 body            | Notes                                                 |
|--------|----------------------------------------------|---------------------|-------------------------------------------------------|
| GET    | `http://hal9000:8080/restdemo/api/health`    | `Health`            | Datasource liveness check. 200 up, 503 if the pool can't give a valid connection in 2s. |
| GET    | `http://hal9000:8080/restdemo/openapi.json`  | OpenAPI 3.0.3 doc   | Hand-maintained static spec served from the WAR root. |

### Response shapes

```json
Product           { "product": "apple",  "quantity": 3, "price": 1.99 }
ProductSnapshot   { "product": "apple",  "quantity": 3, "price": 1.99, "deleted": false }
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
                                 "quantity": 5, "price": 1.99,
                                 "changedBy": "anonymous" },
    { "seq": 2, "op": "update",  "at": "...",
                                 "from": "apple",    "to": "apple_v2",
                                 "quantity": 5, "price": 1.99,
                                 "changedBy": "anonymous" },
    { "seq": 3, "op": "delete",  "at": "...",
                                 "from": "apple_v2",
                                 "quantity": 5, "price": 1.99,
                                 "changedBy": "anonymous" },
    { "seq": 4, "op": "restore", "at": "...",
                                 "to":   "apple_v2",
                                 "quantity": 5, "price": 1.99,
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
| 400    | Bean Validation failure on `/add` (`"product must not be blank"`, `"quantity must be greater than or equal to 0"`, `"price must be greater than or equal to 0.0"`); resource-level checks on `/update` (`"At least one of product, quantity, price must be supplied"`); pagination out-of-range (`limit` not in `[1, 1000]`, `offset < 0`). |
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

Table `"STEVE".customer`:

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

Table `"STEVE".orders`:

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
integrity is the app's responsibility, and `/add` does not currently
validate that the referenced customer/item exist — passing bogus ids
succeeds and writes an orphan row.

**Mutable, not append-only.** Updates, ships, and cancels are plain
`UPDATE`s; the BEFORE-UPDATE trigger rewrites `changed_at`, so every
modification is timestamped automatically.

### Endpoints

| Method | Path             | Request body   | 200 body   | Notes                                                                 |
|--------|------------------|----------------|------------|-----------------------------------------------------------------------|
| POST   | `/add`           | `OrderCreate`  | `Order`    | Requires `customerId`, `itemId`, `quantity` — all must be `>= 1`. Returns the generated `orderId` with `dateOrdered=now()`, `dateShipped=null`, `cancelled=false`. |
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
| 400    | Bean Validation on `/add` (`customerId`/`itemId`/`quantity` null or `< 1`); `/update` with missing `quantity` or `quantity < 1`; `?status` not one of `shipped`/`pending`/`cancelled`; pagination out-of-range. |
| 401    | Missing or wrong BASIC credentials.                                                                      |
| 404    | No order with the given `id` (on `get/{id}`, `update`, `delete`, `ship`, `cancel`).                      |
| 409    | `/update`, `/ship`, `/cancel` on an order in an incompatible state. Body carries a specific reason, e.g. `"Order 1 already shipped; cannot be shipped"` or `"Order 1 is cancelled; cannot be updated"`. |
| 500    | Unmapped `SQLException`.                                                                                 |

## Users and session login

A fourth table plus a parallel auth flow. The three CRUD APIs still sit
behind BASIC auth; the new endpoints under `/api/login` and `/api/me/*`
authenticate via an `HttpSession` established by a form POST. They
deliberately live outside the BASIC `<security-constraint>` blocks so a
browser session can drive them without triggering a BASIC prompt.

### Data model

Table `"STEVE".users` (created by `UserSchema.java`):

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

- **Partial unique index** on `(username) WHERE is_current` — one live
  user per login name.
- **Trigger `users_make_current`** mirrors `inv_make_current` /
  `cust_make_current`: fills in `user_id`, flips the prior current row
  for the same `user_id` off, sets the new row current.
- **Seed**: a single user `Steve` with `password = md5('chicag0')`
  (`2c4ef3ea6ff6c0650a67b78b5873319c`) is inserted at schema init
  unless a current `Steve` already exists.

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
  `HttpSession` is created, `username` is stored as a session
  attribute, and the session id is returned as `sessionKey`. A
  `JSESSIONID` cookie is set with `Path=/restdemo; HttpOnly`.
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
| GET    | `/api/me/customers`                            | —                | `[MyCustomer]`  | The caller's customers. LEFT JOINs orders for per-customer `orderCount`, `pendingCount`, `shippedCount`, and `cancelledCount` (computed with `COUNT(...) FILTER (...)`; the three filtered counts partition `orderCount`). Ordered by `last_name, first_name, customer_id`. `X-Logged-In-As` response header. |
| GET    | `/api/me/customers/{customerId}/orders`        | —                | `[MyOrder]`     | Ownership-checked. LEFT JOINs `inventory` for `itemName` (NULL if the item has been deleted). `X-Customer-Name` response header carries `"<first> <last>"`. 404 if the customer is not the caller's. |
| GET    | `/api/me/items`                                | —                | `[MyItem]`      | All current, non-deleted inventory rows, ordered by `product`. Used by the `new-order.html` picker. |
| POST   | `/api/me/customers/{customerId}/orders`        | form: `itemId`, `quantity` | `Message` | Owner-gated order create. 400 if `itemId`/`quantity < 1` or the item does not exist; 404 if the customer is not yours. `changed_by` = session username. Response is `Message` carrying the new order id (`"Order N created"`). |
| PUT    | `/api/me/orders/{orderId}/quantity`            | form: `quantity` | `Message`       | 400 if `quantity < 1`. Owner-gated; 404 if the order's customer is not yours, 409 if it is already shipped or cancelled. |
| POST   | `/api/me/orders/{orderId}/ship`                | optional `?shipQuantity=N` | `Message`       | Transactional. Owner-gated. Verifies the order is pending, locks the order and the current inventory row, decrements inventory by the ship quantity (appends an `op=update` inventory row carrying product/price forward), then flips `date_shipped = now()`. Without `shipQuantity`: ships the full order quantity. Returns 409 `ShipConflict` `{"message","available","ordered"}` if stock is 0, less than the ordered quantity, or if the inventory item has been deleted — the caller can retry with `?shipQuantity=N` ≤ `available`. With `shipQuantity`: also updates `orders.quantity` to `N` before shipping. 400 if `shipQuantity < 1` or `shipQuantity > orderQty`; 404 if not yours; 409 if already shipped/cancelled. |
| POST   | `/api/me/orders/{orderId}/cancel`              | —                | `Message`       | Flips `cancelled = TRUE`. Owner-gated; 404 / 409 as above.            |
| POST   | `/api/me/orders/{orderId}/uncancel`            | —                | `Message`       | Flips `cancelled = FALSE`. Owner-gated; 404 if not yours, 409 `"order N is not cancelled"` if the order is already pending or shipped. |

Response shapes:

```json
MyCustomer    { "customerId": 4, "firstName": "Richard", "lastName": "Taylor",
                "orderCount": 3, "pendingCount": 2, "shippedCount": 1,
                "cancelledCount": 0 }
MyOrder       { "orderId": 12, "itemId": 138, "itemName": "2x6x8 SPF",
                "quantity": 7,
                "dateOrdered": "2026-11-21T02:51:04Z",
                "dateShipped": "2026-11-24T02:51:04Z",
                "cancelled": false }
MyItem        { "itemId": 162, "product": "100ft Garden Hose",
                "quantity": 46, "price": 44.99 }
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

Four static pages served from the WAR root. `login.html` is open;
`landing.html`, `customer-orders.html`, and `new-order.html` are
server-side gated by `SessionAuthFilter` — any request without a
`JSESSIONID`-backed session returns `302 → login.html` before the file
is served. The pages additionally handle a 401 from `/api/me/*`
in-browser by setting `window.location.href = 'login.html'`, which
covers the case where the session expires mid-page.

| URL                                                  | Purpose                                                              |
|------------------------------------------------------|----------------------------------------------------------------------|
| `http://hal9000:8080/restdemo/login.html`            | UserName / Password form. POSTs form-encoded to `/api/login`. Redirects to `landing.html` on success. |
| `http://hal9000:8080/restdemo/landing.html`          | Session user's customer list. Just above the table: three client-side checkboxes — **pending orders**, **shipped orders**, and **cancelled orders**, all checked by default. Checkbox state is persisted in `localStorage` under the key `landing.filters` (JSON `{pending,shipped,cancelled}`) so the choice survives navigation to `customer-orders.html` / `new-order.html` and back, and across tab reloads. The logout button clears `landing.filters` before redirecting, so a subsequent login starts fresh. Every customer stays visible regardless of checkbox state. The checkboxes do two things: (1) toggle which count fragment appears in each row's Orders cell — each of `N pending`, `M shipped`, `K cancelled` is included only when its checkbox is checked AND its count is `> 0` (so zero-count fragments never render, and a customer with only shipped orders reads `View orders — 3 shipped`); when nothing qualifies, the cell shows just the `View orders` link (or `No orders` for `orderCount == 0`); (2) rows that match any checked box — i.e. `(pending checked AND pendingCount > 0) OR (shipped checked AND shippedCount > 0) OR (cancelled checked AND cancelledCount > 0)` — get a yellow background (`#fef9c3`, hover `#fef08a`) to call them out. Columns: **Name** in `Lastname, Firstname` format; **Orders** — a `View orders` link to `customer-orders.html?customerId=X` followed by `— P pending, S shipped, K cancelled` where each fragment is included only when its checkbox is checked AND its count is `> 0`; a customer with `orderCount == 0` shows a muted `No orders`; **Actions** — a per-row **New order** button linking to `new-order.html?customerId=X`. Bottom **Log out** button POSTs to `/api/logout` and navigates to `login.html` (navigates even if the POST fails, so a broken network still gets the user out). |
| `http://hal9000:8080/restdemo/customer-orders.html`  | `?customerId=X`. Title is driven by `X-Customer-Name`. Columns: Order ID, Item (name), Qty (clickable → `prompt()` to edit), Ordered, Shipped, Status, actions. Pending rows: **Ship** + **Cancel**. Cancelled rows: **Uncancel**. Shipped rows: disabled Cancel. **Ship** confirms, calls `/api/me/orders/{id}/ship`; on a 409 `ShipConflict` with `available > 0` prompts "Only N in inventory (ordered M). Ship N instead?" and retries with `?shipQuantity=N`; on `available == 0` alerts "Cannot ship… none in inventory." Defaults to **pending only**; the full result set is kept client-side and re-rendered. Count line reads `N pending (M cancelled or shipped)` — the "M" count is all non-pending rows (shipped + cancelled). Bottom row: **← Back to My Customers** and a toggle button — **Show all orders (M cancelled or shipped)** (reveals shipped + cancelled rows) which flips to **Show pending only** when expanded. The toggle hides itself when there are no non-pending rows to reveal. |
| `http://hal9000:8080/restdemo/new-order.html`        | `?customerId=X`. Title is driven by `X-Customer-Name`. Item `<select>` populated from `/api/me/items` (`product ($price, N in stock)`), quantity input capped at the selected item's current stock (`<input max=N>`, re-synced on every dropdown change; stale values clamp down), **Create order** submit (disabled with "Selected item is out of stock." when stock is 0), and a **← Back to My Customers** button. The `/api/me/items` fetch uses `cache: 'no-store'` so each landing re-reads current stock. On success, redirects back to `landing.html`. The cap is UI-only — `/api/me/customers/{customerId}/orders` does not reject `quantity > stock`. |

## Deployment

- GlassFish 8 at `/usr/local/glassfish8` (domain `domain1`). Systemd
  unit in `ops/glassfish.service`.
- Postgres 17 on `hal9000:5432`. Database `STEVE` (uppercase, case
  sensitive); schema `"STEVE"`. The JDBC pool is `jdbc/steve`.
- Both services are enabled; manual control:
  `systemctl {start,stop,restart} {postgresql-17,glassfish}`.
- Liveness check:
  `curl http://hal9000:8080/restdemo/api/health` (returns `{"status":"UP","db":"UP"}`).
- API spec:
  `curl http://hal9000:8080/restdemo/openapi.json` (static, hand-maintained; update it when adding or changing endpoints).

## Authentication

`/api/inventory/*`, `/api/customer/*`, and `/api/orders/*` are all
protected by **BASIC auth** against GlassFish's built-in **file
realm**, under the same `inventory-user` role. Config is in three
files:

- `src/main/webapp/WEB-INF/web.xml` declares three `<security-constraint>`
  blocks (one per URL pattern) sharing the `inventory-user` role, plus
  the BASIC login config pointing at the `file` realm.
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

Users live in the `file` realm. Create/list/delete via `asadmin`:

```sh
GF=/usr/local/glassfish8/glassfish/bin/asadmin

# Create alice in group 'inventory' (which maps to role inventory-user)
PW=$(mktemp)
echo "AS_ADMIN_USERPASSWORD=alice-pw-1" > "$PW"
$GF --passwordfile "$PW" create-file-user --groups inventory alice
rm -f "$PW"

$GF list-file-users                          # all users in the file realm
$GF list-file-groups --name alice            # groups alice is in
$GF delete-file-user alice                   # remove
```

The pre-provisioned demo users are `alice` (password `alice-pw-1`) and
`bob` (password `bob-pw-1`), both in group `inventory`. They exist on
the running GlassFish; re-run the asadmin commands above on any fresh
install.

### Calling an authed endpoint

```sh
# Succeeds: alice has role inventory-user
curl -u alice:alice-pw-1 http://hal9000:8080/restdemo/api/inventory/get

# 401: no credentials
curl -i http://hal9000:8080/restdemo/api/inventory/get

# 401: wrong password
curl -i -u alice:wrong-pw http://hal9000:8080/restdemo/api/inventory/get

# The authenticated user is recorded in changed_by on each insert:
curl -u bob:bob-pw-1 -X POST -H 'Content-Type: application/json' \
     -d '{"product":"widget","quantity":5,"price":2.50}' \
     http://hal9000:8080/restdemo/api/inventory/add
curl -u alice:alice-pw-1 \
     http://hal9000:8080/restdemo/api/inventory/history/widget
# .entries[0].changedBy == "bob"
```

## Regression tests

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

```sh
./inventory_regression.sh           # against hal9000:8080, auth as alice
./inventory_regression.sh --clean   # TRUNCATE "STEVE".inventory and "STEVE".customer first
BASE=http://localhost:8080/restdemo/api/inventory ./inventory_regression.sh
AUTH=bob:bob-pw-1 ./inventory_regression.sh   # auth as bob instead
```

Env vars:

| Var          | Default                                             | Purpose                                         |
|--------------|-----------------------------------------------------|-------------------------------------------------|
| `BASE`       | `http://hal9000:8080/restdemo/api/inventory`        | Inventory base URL.                             |
| `AUTH`       | `alice:alice-pw-1`                                  | BASIC credentials for every inventory call.     |
| `AUTH_ALT`   | `bob:bob-pw-1`                                      | Second identity used by the two-user `changedBy` test. |
| `PGHOST`, `PGUSER`, `PGDATABASE`, `PGPASSWORD`, `PSQL` | hal9000/steve/STEVE/... | Only read when `--clean` is passed.             |

Requires `curl` and `jq`. `--clean` additionally needs `psql` with
`PGPASSWORD` set (or an entry in `~/.pgpass`).

The suite prints one line per check (`PASS`/`FAIL`, status, and a
copy-pasteable curl command), and exits non-zero if any check failed.
