# Plant journal Grafana dashboard

The NAS scraper is configured outside this repository. See [metric interpretation](../specs/operational.md#metrics).

## Push a change

```sh
./push.sh
```

Edit `plant-journal-dashboard.json` and run the script again. Grafana loads the provisioned dashboard without a restart. UI edits do not persist to the file.
