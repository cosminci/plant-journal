# plant-journal operations

## Alerts

Inspect container logs for startup, write, and background failures. The deployment has no configured alerts.

## Metrics

The service does not depend on a scraper. See [Grafana provisioning](../grafana/README.md) to update the dashboard.

- Join current display names from the info series onto identifier-based series. Do not group historical events by a mutable name.

- Plant count and plant info series read the journal at each scrape. A failed read omits the affected series from that scrape.

- Event counters reset at process restart and do not reconstruct journal history. Plot increases over a time interval.

- The attention feed gauge measures recent heartbeats. Use it as an activity signal, not an exact connection count.

- The service omits the request-in-flight gauge because Tapir leaks counts for ignored endpoints.

## Scaling characteristics

Opening the cemetery loads archived histories, so its cost grows with that history. Watering attention limits the sample per plant, but may read across several gaps between dormancy periods to fill it.

## Runtime dependencies

`application.conf` defines defaults. Settings do not require overrides. Invalid settings prevent startup and identify the failing field.

The service needs a writable SQLite journal and a separate writable photo directory.

## Local data and refresh

Local services bind to loopback. Local edits never sync to the NAS.

Refresh takes a consistent SQLite snapshot without stopping NAS writes. It does not copy photos. The launcher asks before replacing an existing journal and validates the snapshot before atomic replacement.

## Deployment topology

Run one container with no replicas. `unraid/plant-journal.xml` owns the container settings. Include the journal in Appdata Backup; back up the separate photo directory independently.

Follow the [Unraid runbook](../unraid/README.md) for deployment and [security guidance](../SECURITY.md) for exposure.

## Schema consolidation

1. Fold the final schema into a schema-only V1 and remove superseded migrations. Verify that V1 creates the same schema as the full migration chain.
2. Pause WUD before [publishing](../ci/specs/operational.md#publishing). Start the new image with an empty database and a separate photo directory, then stop it.
3. On the NAS, confirm that all old migrations ran and resolve pending photo writes with the old image. Stop the app, take a SQLite `.backup`, and retain the old image and photo directory.
4. Import all application rows from the backup in one transaction, using explicit column lists and copying parent tables first. Keep the new Flyway history.
5. Before swapping the database, verify that all rows match, `PRAGMA integrity_check` returns `ok`, and `PRAGMA foreign_key_check` returns no rows. Deploy the new image, check startup and journal reads, then resume WUD.

If deployment fails, keep WUD paused and stop the app. Preserve any post-cutover writes before restoring the backup and old image together.
