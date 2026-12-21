# Pipeline operations

## Engine storage

```mermaid
flowchart LR
  Entry["Pre-push / build / release"] --> Engine["Volume-backed engine<br/>Require OverlayFS"]
  Engine --> Cleanup["Remove engine and volume on exit"]
```

For direct commands, use `bash scripts/with_dagger_engine dagger ...`, through `scripts/dagger_call` for functions that read Git.

Use the [local product commands](../../README.md#product-commands) for affected checks and image builds. Git reads run on the host so the engine does not need access to the primary checkout from a linked worktree.

The garbage-collection target is not a hard disk quota. OverlayFS avoids full-filesystem snapshot copies.

SIGKILL or Docker failure can leave resources behind. Inspect containers labelled `dagger.ephemeral=true` and remove only idle containers and their attached volumes.

## Dependency maintenance

Refresh container image pins with `dagger lock update` during maintenance.

Dependabot patch and minor updates can squash-merge automatically after required checks pass. Major and unclassified updates stay manual.

Require `Verify changed components` from GitHub Actions on the default branch. Keep the pinned `dependabot/fetch-metadata` action on the Actions allowlist.

The auto-merge workflow needs `pull_request_target` for a write-capable token and a workflow-scoped Actions policy allowing that event, without actor restrictions. It must not check out or execute PR code.

After changing the workflow or its policy, replay a Dependabot PR event and confirm that an eligible update enables auto-merge. Local checks cannot prove that GitHub accepts the event or grants the required token permissions.

## Actions cache

```mermaid
flowchart LR
  Actions["Repository Actions cache"] -->|Restore| Snapshot["Runner temporary snapshot"]
  Snapshot -->|Import| Session["Single Dagger session:<br/>verify, then export"]
  Session -->|Successful snapshot| Snapshot
  Snapshot -->|Save within budget| Actions
```

Verification reruns tests for current-run coverage and regenerates the contract for comparison. Release compilation does not reuse coverage or contract targets.

Oversized snapshots are not saved. Snapshots share GitHub's [repository cache allowance and eviction policy](https://docs.github.com/en/actions/concepts/workflows-and-actions/dependency-caching#usage-limits-and-eviction-policy).

Restore does not cross dependency, backend runtime-resource or monthly generations. Resource changes invalidate cached sbt output so removed migrations cannot survive on the classpath. GitHub's branch scope isolates PR saves from `main`. Release verification restores trusted `main` state and does not save it.

## Publishing

GitHub Actions uses separate job tokens to publish the package and push the provenance tag. It does not use a personal access token.

GHCR package visibility is set outside the workflow. Public packages allow anonymous pulls. If the package is private, configure a read-only package credential on each puller. Keep credentials out of the Unraid template.

Deploy a published version tag. The release does not publish a `latest` alias.
