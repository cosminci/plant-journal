# Plant-journal safety


- contract/ is generated and read-only; regenerate and commit it rather than editing it.

- Changed tapir endpoints or contract/ require `dagger api call contract-drift`.

- Every change passes affected `bash scripts/with_dagger_engine sh scripts/dagger_call verify`; add `--all` when impact is uncertain.

- Component backend/frontend/pipeline gates and 100% coverage remain enforced by configuration.

- Never commit anything under `.local/`; household garden notes stay in `.local/garden-plan/`.
