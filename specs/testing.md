# plant-journal testing

## Strategy

- Prove which repots update substrate through the journal boundary. Use real SQLite to prove that a failed substrate write rolls back its operation write.

- Exercise stored-data corruption, status-filtered reads, and pagination with real SQLite. Substituting storage cannot establish whether decoding and query boundaries isolate malformed rows or preserve ordering.

- Prove schema upgrades against legacy SQLite rows, independently of reader adapters. A successful read alone cannot show that a migration kept other tables or rejected an incomplete backfill.

- Exercise resource-specific HTTP translation through the actual endpoint interpretation, and browser reconciliation with independently changing journal and attention responses. Neither the domain service nor the generated schema alone proves that failures and stale projections cannot look like successful current data.

## Validation beyond isolated tests

Reduced-motion presentation depends on a browser media query rather than application logic; inspect the rendered behavior under that preference.

Photo upload and lazy pagination lack end-to-end browser coverage. Isolated tests do not prove the native file-picker handoff or scroll-triggered loading.
