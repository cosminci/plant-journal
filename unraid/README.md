# Plant journal on Unraid

## Install

1. Check [package visibility and pull credentials](../ci/specs/operational.md#publishing).

2. Import `unraid/plant-journal.xml` as a Docker user template. Select the image tag from the publish workflow output. See the [release lifecycle](../ci/specs/design.md#release-lifecycle).

3. Before applying, make both mount paths writable as the template's path descriptions state.

4. If you use WUD, configure it in the saved template to watch timestamped release tags. Use `wud.watch=true` and `wud.tag.include=^\d{4}\.\d{1,2}\.\d{1,2}-T\d{6}$`.

5. Check [backup coverage](../specs/operational.md#deployment-topology) and [supported exposure](../SECURITY.md), then apply the template.

## Schema consolidation

The consolidated V1 creates the complete schema for an empty journal. It cannot upgrade a database with the previous V1–V5 history. Do not repair or replace Flyway history to bypass validation.

Pause automatic updates before publishing this version. Before deploying it to an existing journal, stop writes and back up the database. Resolve pending photo-write intents through startup reconciliation with the old image before export.

Create a fresh database with the new image, then stop it and import application rows with explicit column lists. Import plants before operations, photo records and dormancy periods. Preserve identifiers, catalogs, substrate mixes and completed photo-write intents. Keep the fresh Flyway history and leave the photo directory unchanged.

Before replacement, compare every imported row with the backup and run SQLite integrity and foreign-key checks. Keep the old database and image together for rollback. Resume automatic updates only when the new database is ready.

## Update and recover

After an update, check the service from the LAN and tailnet. Confirm that existing journal entries remain available.

If you must roll back, check [storage compatibility](../specs/contracts.md#stored-data). Stop the container in Unraid. Restore a backup compatible with the selected image, then apply that image tag in the saved template. An older backup omits entries recorded after it.
