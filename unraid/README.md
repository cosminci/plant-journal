# Plant journal on Unraid

## Install

1. Check [package visibility and pull credentials](../ci/specs/operational.md#publishing).

2. Import `unraid/plant-journal.xml` as a Docker user template. Select the image tag from the publish workflow output. See the [release lifecycle](../ci/specs/design.md#release-lifecycle).

3. Before applying, make both mount paths writable as the template's path descriptions state.

4. If you use WUD, configure it in the saved template to watch timestamped release tags. Use `wud.watch=true` and `wud.tag.include=^\d{4}\.\d{1,2}\.\d{1,2}-T\d{6}$`.

5. Check [backup coverage](../specs/operational.md#deployment-topology) and [supported exposure](../SECURITY.md), then apply the template.

## One-time dormancy migration

1. For a database created before dormancy, pause auto-updates, stop the app, and back up the journal.

2. On Unraid, run the new image once with `--migrate-only` and the existing database mount and settings. For a local journal, run from `backend/`:

   ```sh
   mise exec -- sbt -Dgardening.storage.db-path="$PWD/../.local/gardening.db" "run --migrate-only"
   ```

3. With the app still stopped, run the following in `sqlite3 -bail` against that same database:

   ```sql
   begin;

   update plant
   set registered_at = coalesce(
       (select min(date) from operation where plant_id = plant.id),
       strftime('%Y-%m-%dT%H:%M:%f000000Z', 'now')
   )
   where registered_at is null;

   update operation
   set is_watering = (
       kind = 'Care' and exists (
           select 1 from json_each(operation.payload, '$.actions')
           where value = 'Watered'
       )
   )
   where is_watering is null;

   commit;
   ```

4. Start the updated app. Check existing journal entries before resuming auto-updates.

The later calendar-day migration does not repeat the backfill. Back up the journal before upgrading and reload open journal tabs afterward.

## Update and recover

After an update, check the service from the LAN and tailnet. Confirm that existing journal entries remain available.

If you must roll back, check [storage compatibility](../specs/contracts.md#stored-data). Stop the container in Unraid. Restore a backup compatible with the selected image, then apply that image tag in the saved template. An older backup omits entries recorded after it.
