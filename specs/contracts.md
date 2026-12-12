# plant-journal contracts

## HTTP

Generated OpenAPI at `contract/openapi.yaml` defines the HTTP API.

## Attention feed

The WebSocket at `/attention/feed` sends JSON text frames matching the `AttentionProjection` schema in OpenAPI. After the initial projection, the server emits a projection only when its measurement time changes. The client replaces its previous projection with each accepted message and clears it on a malformed frame.

Projections omit plants that were dormant at measurement time. An absent plant does not establish dormancy.

The client reconnects after a close or a failed connection attempt until it unsubscribes. A new connection receives the current projection, not a replay.

## Stored data

Rewriting V1 invalidates existing Flyway history. Use the [schema consolidation runbook](operational.md#schema-consolidation) to move data to a fresh journal. An older image may not read a newer journal.

The journal stores photo records in SQLite and content separately. On startup the service attempts to reconcile interrupted photo writes. This is not a check for missing files after an independent restore.
