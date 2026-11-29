# plant-journal contracts

## HTTP

Generated OpenAPI at `contract/openapi.yaml` defines the HTTP API.

## Attention feed

The WebSocket at `/attention/feed` sends complete attention projections from server to client. Replace the previous projection on each message.

Projections omit plants that were dormant at measurement time. An absent plant does not establish dormancy.

The client owns reconnection. A new connection receives the current projection, not a replay.

## Stored data

Migrations advance the journal schema. An older image may not read a newer journal.

The journal stores photo records in SQLite and content separately. On startup the service attempts to reconcile interrupted photo writes. This is not a check for missing files after an independent restore.
