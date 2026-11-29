# Pipeline design

## Overview

The pipeline selects checks by affected component. Actions cache snapshots avoid recompiling unchanged Scala sources on fresh runners.

## Domain model

```mermaid
flowchart LR
  Changes --> Selection["None / some / all affected"]
  Selection --> Backend & Frontend & Pipeline
  Contract["Generated contract change"] --> Backend & Frontend
```

A backend change also verifies contract drift because the backend owns the API contract and the frontend consumes it.

## Release lifecycle

```mermaid
flowchart LR
  Dispatch["Manual dispatch on main"] --> FullVerify["Full verification"]
  FullVerify --> Version["Assign version"]
  Version --> Lookup{"Registry confirms tag absent?"}
  Lookup -->|No or lookup failed| Stop["Stop before publishing"]
  Lookup -->|Yes| Publish["Build and publish image"]
  Publish --> Tag["Push annotated Git tag for provenance"]
  Tag -->|Push failed| Recover["Image remains published:<br/>use its revision to recreate and push only the Git tag"]
```

Verification does not build the runtime image. Building and publishing do not rerun verification.
