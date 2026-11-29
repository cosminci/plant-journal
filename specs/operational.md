# plant-journal operations

## Alerts

Inspect container logs for startup, write, and background failures. The deployment has no configured alerts.

## Metrics

The service does not depend on a scraper. See [Grafana provisioning](../grafana/README.md) to update the dashboard.

- Join current display names from the info series onto identifier-based series. Do not group historical events by a mutable name.

- Event counters reset at process restart and do not reconstruct journal history. Plot increases over a time interval.

- The attention feed gauge measures recent heartbeats. Use it as an activity signal, not an exact connection count.

- The service omits the request-in-flight gauge because Tapir increments it for ignored endpoints, including the attention feed and `/metrics`, but never decrements it for them.

## Scaling characteristics

Opening the cemetery loads archived histories, so its cost grows with that history. Attention bounds watering-history reads per plant.

## Runtime dependencies

`application.conf` defines defaults. Settings do not require overrides. Invalid settings prevent startup and identify the failing field.

The service needs a writable SQLite journal and a separate writable photo directory. Startup refuses a journal whose dormancy backfill is incomplete. See the [one-time migration](../unraid/README.md#one-time-dormancy-migration).

## Local data and refresh

Local services bind to loopback. Local edits never sync to the NAS.

Refresh takes a consistent SQLite snapshot without stopping NAS writes. It does not copy photos. The launcher asks before replacing an existing journal and validates the snapshot before atomic replacement.

## Deployment topology

Run one container with no replicas. `unraid/plant-journal.xml` owns the container settings. Include the journal in Appdata Backup; back up the separate photo directory independently.

Follow the [Unraid runbook](../unraid/README.md) for deployment and [security guidance](../SECURITY.md) for exposure.
