# Agent notes

Instructions for an automated agent that works in this repository.

## Commands

```console
mill --no-server __.compile
mill --no-server core.test collector.test heuristics.test report.test store.test cli.test
mill --no-server itest.test           # needs Docker
mill --no-server lint.check           # CI gate
mill --no-server lint.fmt             # apply formatting
mill --no-server lint.fix             # apply lint fixes
```

CI runs the six unit suites through `nix develop -c mill --no-server`, then
`itest.test`. The `lint.yml` workflow runs `lint.check`.

If Docker is not available, compile the integration suite with
`mill --no-server itest.test.compile` and let CI run the tests.

## Style

- Match the existing shape. Use `match` with guards to select a value. Do not
  write `if`/`else if` chains for that.
- Keep functions small and names concrete.
- scalafmt and scalafix are mandatory. `-Werror` and `-Wunused:all` make warnings
  fatal.
- Keep the layering. `core` has no dependencies. `heuristics` and `report` are
  pure. Only `collector`, `store` and `cli` do IO.

## Invariants

- Cite evidence from the snapshot. Do not invent numbers.
- Give each fix runnable SQL and honest caveats.
- Keep the snapshot envelope (`format`, `version`). Bump the version when the
  schema changes.
- Keep rule ids stable. Findings must correlate across runs.

## Roadmap

Near-term:

1. Prefix-covered duplicate detection: report `(a)` when `(a, b)` exists.
2. Fold `--explain` output into the statement findings.
3. SARIF export so findings annotate a pull request.

The final result is one binary. It answers "what is wrong now" from one
snapshot and "is this regressing" from two. It prints ranked findings with fixes
you can paste into `psql`. It does not invent numbers.
