# Event gift cards (coordinated integration)

This branch preserves the existing Bukkit-only `eventCardV1(String action, String ref, int cents, String id)` Java API. It is intentionally not a player/console command.

- Call off the primary server thread from the single authoritative JarvisCore payout worker. The method must not be used as a public web endpoint.
- The reference is the canonical UUID pair `matchUuid/playerUuid`; notes bind the original store card to that reference. Amounts are integer USD cents between 1 and 15000.
- `create`: checks the configured store's currency via `GET /information` before sending the POST. Returns only the verified numeric card ID. It does not automatically retry.
- `find`: read-only reconciliation across the documented paginated listing. Returns an existing, matching ID, or an empty string only after a complete stable scan. Duplicate cards, unstable/incomplete pagination, malformed data, void cards and amount/currency mismatches fail closed.
- `reveal`: fetches the original ID and revalidates its reference and starting balance before returning the 16-digit code. Use only for authenticated owner delivery; never log it. The coordinator stores the card ID, not the bearer code.
- A timeout, exception, crash, an empty lookup or an interrupted reply is **not authorization to create a second card**. JarvisCore must durably reserve attempts and reconcile or hold for manual review.
- Complimentary event payouts are not purchase transactions and must never be included in lifetime spend.

API fields verified against [Tebex Plugin API endpoints](https://docs.tebex.io/plugin/endpoints), including store currency and gift card creation, lookup and pagination. The unit tests use an injected synthetic transport and never contact a live store. A staging JAR must be reviewed before any deployment.
