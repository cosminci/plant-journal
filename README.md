# plant-journal

A journal of the household's house plants and their dated care, built for the home NAS. This README is the index; each document below owns its area.

- [Design principles](DESIGN-PRINCIPLES.md).

- [Contribution guidance](CONTRIBUTING.md).

- [Agent guidance](AGENTS.md).

- [GLOSSARY.md](GLOSSARY.md) — domain terms.

- Product: [design](specs/design.md), [contracts](specs/contracts.md), [testing](specs/testing.md), [operations](specs/operational.md).

- Pipeline: [design](ci/specs/design.md), [testing](ci/specs/testing.md), [operations](ci/specs/operational.md).

- [Unraid deployment](unraid/README.md).

- [Grafana provisioning](grafana/README.md).

- `LICENSE` — MIT.

- [SECURITY.md](SECURITY.md) — intended deployment and vulnerability reporting.

## Local development

Install the toolchain from `.mise.toml` with `mise install`. Install Python 3 and Docker.

Enable the repository's pre-push check with `git config core.hooksPath .githooks`.

```sh
npm ci --prefix frontend
mise exec -- python3 scripts/local.py
```

The launcher serves the local UI at `http://127.0.0.1:5173` and API at `http://127.0.0.1:8080`, using ignored `.local/` state. Ctrl-C stops both; `GARDENING_PORT` and `GARDENING_DEV_PORT` override occupied ports.

Optional NAS refresh needs locally configured SSH and NAS `sqlite3`:

```sh
GARDENING_NAS_SSH=tower.lan \
GARDENING_NAS_DB_PATH=/mnt/user/appdata/plant-journal/gardening.db \
mise exec -- python3 scripts/local.py --refresh
```

See [local data and refresh](specs/operational.md#local-data-and-refresh) for snapshot guarantees. For a journal created before dormancy, follow the [one-time migration](unraid/README.md#one-time-dormancy-migration).

## Product commands

| Task | Command |
| --- | --- |
| Affected / all checks | `bash scripts/with_dagger_engine sh scripts/dagger_call verify [--all]` |
| Contract regeneration | `cd backend && sbt "runMain gardening.app.GenerateOpenApi ../contract/openapi.yaml" && cd ../contract && npm run generate` |
| Runtime image | `bash scripts/with_dagger_engine sh scripts/dagger_call build-image` |

Use `bash scripts/with_dagger_engine dagger functions` to discover other entrypoints; call those taking `--git-context` through `scripts/dagger_call`. See [engine storage safeguards](ci/specs/operational.md#engine-storage) before running Dagger locally.
