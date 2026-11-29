# Plant journal on Unraid

## Install

1. Check [package visibility and pull credentials](../ci/specs/operational.md#publishing).

2. Import `unraid/plant-journal.xml` as a Docker user template. Select the image tag from the publish workflow output. See the [release lifecycle](../ci/specs/design.md#release-lifecycle).

3. Before applying, make both mount paths writable as the template's path descriptions state.

4. If you use WUD, configure it in the saved template to watch timestamped release tags. Use `wud.watch=true` and `wud.tag.include=^\d{4}\.\d{1,2}\.\d{1,2}-T\d{6}$`.

5. Check [backup coverage](../specs/operational.md#deployment-topology) and [supported exposure](../SECURITY.md), then apply the template.

## Legacy journal upgrade

Back up the journal before upgrading. If the upgrade stops because a plant has no registration history, recover its registration date from a trusted record before retrying. Do not substitute the upgrade date.

## Update and recover

After an update, check the service from the LAN and tailnet. Confirm that existing journal entries remain available.

If you must roll back, check [storage compatibility](../specs/contracts.md#stored-data). Stop the container in Unraid. Restore a backup compatible with the selected image, then apply that image tag in the saved template. An older backup omits entries recorded after it.
