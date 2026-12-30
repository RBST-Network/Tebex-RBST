# RBST Store for Bukkit and Paper

Install exactly one Bukkit Tebex JAR. Keep the existing Tebex data directory and server key. No second queue or separate secret is needed for catalogue and payment polling. The existing BuycraftX migration remains in place. Full stop and start only. Take a backup first and test on staging with a separate test server key and isolated ledger. Other platform builds do not include the menus.

## Player and staff flow

- With rbst.store.staff.lookup, /purchases opens all recorded orders across the connected store ledger, newest first. Click an order to inspect the buyer, or My Purchases for your personal history. Orders without a buyer UUID remain visible but cannot open an account. The existing admin and modification permissions are unchanged.
- For other players, /purchases shows the account's recorded order totals by currency, products, gifts, subscriptions, deliveries and history. Use Orders to see the price for a whole checkout. Delivery rows are never counted in revenue.
- /recoverpurchases verifies eligible ranks through LuckPerms. It cannot issue keys or currency. An unmapped purchase remains visible.
- /purchases <name or UUID> inspects an account, including offline accounts. Use UUID if an alias is ambiguous. Join records, payment UUIDs and the upstream Floodgate resolver identify accounts. A name alone never authorizes ownership.
- /storeadmin opens operations. Select a product on a player account for verification, notes, replay or rank changes. Create grant opens the live catalogue. A grant is one local complimentary unit and never charges a card or creates a real payment. Use separate confirmations for additional units.
- Complete the requested action with /storeadmin confirm TOKEN [days or destination UUID] reason within 60 seconds. A new request replaces the old one. Do not include email addresses, payment credentials or personal details in reasons. Server command logs may retain them. Inspect Attempts and the staff audit after any failure. Do not blindly replay an uncertain dispatch.

Permissions default to false for staff, including operators. Grant rbst.store.staff.lookup for account access, then separately grant history, notes, verify, grant, revoke, transfer, extend and redeliver as required under the same prefix. Dashboard access requires admin and lookup. Audit and analytics have additional audit and analytics nodes. Players have rbst.store.purchases and rbst.store.recover by default. Import is console-only.

## Persistence and permissions

SQLite starts automatically at plugins/Tebex/rbst-store.db. Back up the database with SQLite backup tooling or stop the server before copying the directory including WAL files. For network persistence provide RBST_STORE_JDBC (jdbc:mariadb://host:3306/database or jdbc:mysql://host:3306/database), RBST_STORE_USER and RBST_STORE_PASSWORD through the environment. Use a dedicated database and TLS. Choose storage before going live. Changing URLs does not transfer existing data. Use one store per database. Use a single primary backend for administrative changes and optional webhooks. Other backends must have the same product mapping. No automatic failover to an empty database.

The rbst_store table has separate keyed records for accounts, aliases, products, payments, items, subscriptions, events, command deliveries, reviews, attempts and audit notes. The payment identifies the buyer. Item ownership is separate. Changing an entitlement does not rewrite billing history. Protect the data directory and database credentials.

## Fulfilment policy

Normal Tebex delivery continues from the existing remote command queue. The observer records queue IDs, package IDs and dispatch outcomes without copying commands. Dispatched means the console accepted the command. It does not prove inventory receipt. Review and reconcile failed deliveries before any retry.

After first start, review plugins/Tebex/rbst-products.properties. No store-specific product IDs are bundled. Grant and recovery mappings require a verified package ID, since a product title cannot safely identify a reward. Restart after changes.

- product.123=rank:divine:0 maps a single permanent direct rank. For temporary products use days instead of zero. Supported groups are starter, champion, elite, celestial, divine and everfrost. Use only on products with precisely these semantics. Do not map bundles, upgrade deltas or subscriptions as permanent ranks.
- product.456=tag issues a manual custom slot using the existing rbstcustomtags grant command and a stable request receipt. Requires the RBST Custom Tags Skript. Restore its own ledger independently after resets. Reuse the original receipt for a paid slot. Never issue a new receipt to recover an uncertain tag.
- product.789=command:examplegrant {uuid} 1 {receipt} configures one operator-reviewed console command. Use only idempotent UUID-based reward commands. The template comes from disk, never player input. An automatic consumable retry is not offered. Staff retry requires a single known failed command, a single product, quantity one and no prior retry.

Recovery requires an approved mapped rank, known remaining term and either an existing manager grant or a recent confirmed payment with a single successful matching dispatch. Subscription, multi-line and ambiguous cases stay with staff. Only directly managed ranks support removal, transfer or extension. Verify the LP node before altering one, especially if other plugins also grant that group. A transfer cannot transfer billing, subscription liability or consumption history. Any uncertain external operation remains marked Review. Reconcile against LP and the store before manually resolving a pending attempt. Refunds and disputes hold recovery. The upstream queue remains responsible for configured refund and expiry commands. Monetary refunds stay in the Tebex dashboard.

## Synchronisation and historical import

The payment feed is requested in pages and periodically refreshed. The SDK player lookup supplements orders for a verified UUID. Some stores or API versions may restrict access or omit product lines. Check feed health, review entries and compare recorded totals against the creator dashboard before calling history complete. Missing product details cannot be reconstructed from a payment total. Original labels such as RBST++, RBST+, Unreal and Unreal+ have review suggestions only. Confirm grandfathered exceptions against purchase IDs. No automatic rank based on a historical title.

For additional history use a redacted UTF-8 tab-separated file named plugins/Tebex/history.tsv. Header in order:

    transaction	buyer_uuid	timestamp	amount	currency	status	package_id	product	quantity	recipient_uuid	line

Use ISO UTC or Unix seconds, uppercase currency, total checkout amount repeated per line, full UUIDs, and a one-based occurrence number per package within the checkout. Payment statuses include 1 complete, 2 refunded, 3 chargeback, 18 declined, 19 pending and 21 refund pending. No quoting, embedded tabs, emails or payment method columns. Limit each batch to 25 MB. Back up, run console command storeadmin import confirm and inspect the result. Matching keys update rather than duplicate. Import never runs a command. Existing transaction status takes precedence.

For timely refunds, disputes and recurring payments, set a separate RBST_WEBHOOK_SECRET from Tebex and optionally RBST_WEBHOOK_PORT (18741 by default). Terminate HTTPS at a trusted reverse proxy and forward only POST /tebex to 127.0.0.1 on this port. Preserve the raw bytes and X-Signature, restrict ingress to Tebex, and register the HTTPS URL in the creator panel. Select payment and recurring-payment events. Validation and event requests require valid signatures. Duplicate events are ignored. Without this setup polling still runs and subscription history can be incomplete.

Trusted in-process integrations may call getPurchaseManager().historyFor(UUID) on the plugin. It returns a future of redacted product summaries. Bind to a verified account and authenticate staff before exposing via a site or billing bot. No public history endpoint is installed.

## Acceptance and rollback

Run ./gradlew :bukkit:test :bukkit:shadowJar. Test join, offline aliases, Java and Bedrock menus, click and drag containment, missing permissions, stale confirmations, one paid test order, offline delivery, cancellation, duplicate webhook, refund hold, wrong UUID, manual grant, expired rank, disconnect and restart. Verify that no pre-existing Tebex queue command is sent twice. Test MariaDB against an isolated instance before switching databases. Keep the previous JAR. Roll back with the server stopped and retain the ledger and store configuration for reconciliation.
