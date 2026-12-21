# pgtop

[![Scala](https://img.shields.io/badge/Scala-%23DC322F.svg?logo=scala&logoColor=white&style=flat-square)](https://www.scala-lang.org)
[![Mill](https://img.shields.io/badge/build-Mill-FF5A5F?style=flat-square)](build.mill)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-12%2B-4169E1?logo=postgresql&logoColor=white&style=flat-square)](https://www.postgresql.org)
[![Nix flake](https://img.shields.io/badge/Nix-flake-5277C3?logo=nixos&logoColor=white&style=flat-square)](flake.nix)
[![ci](https://img.shields.io/github/actions/workflow/status/4ster-light/pgtop/ci.yml?branch=main&style=flat-square&label=ci)](https://github.com/4ster-light/pgtop/actions/workflows/ci.yml)
[![lint](https://img.shields.io/github/actions/workflow/status/4ster-light/pgtop/lint.yml?branch=main&style=flat-square&label=lint)](https://github.com/4ster-light/pgtop/actions/workflows/lint.yml)
[![License: GPLv3](https://img.shields.io/badge/license-GPLv3-blue?style=flat-square)](LICENSE)

`pgtop` connects to a PostgreSQL instance, reads the workload statistics the
server already keeps, and prints **ranked findings with a ready-to-run fix**.
Not a dashboard: every line is advice, every finding shows its evidence, and the
suggested SQL can be pasted into `psql`.

![pgtop report](img/report.svg)

## Contents

- [Why](#why)
- [What it reports](#what-it-reports)
- [Quick start](#quick-start)
- [Output formats](#output-formats)
- [SARIF export](#sarif-export)
- [Snapshots and diffing](#snapshots-and-diffing)
- [How the rules decide](#how-the-rules-decide)
- [Architecture](#architecture)
- [Build and tooling](#build-and-tooling)
- [Flake outputs](#flake-outputs)
- [Quality gates](#quality-gates)
- [Requirements](#requirements)
- [Limitations](#limitations)
- [License](#license)

## Why

`pg_stat_*` is full of answers, but it reports counters, not conclusions. You
still have to know that 3.6K sequential scans over a million rows matter, that an
index with zero scans costs write throughput, and that an idempotent
`CREATE INDEX CONCURRENTLY` is the safe way to fix the first one.

`pgtop` does that reading for you:

- **Actionable, not descriptive**: each finding carries a severity, the numbers
  behind it, and SQL that fixes it.
- **Ranked**: critical first, then by the rule's own impact estimate.
- **Read-only**: only queries the statistics views; `EXPLAIN` runs are opt-in and
  rolled back.
- **Snapshot files contain query text**: `save` writes the `pg_stat_statements` text it
  read, so treat a snapshot as sensitive as the database log.
- **Honest about uncertainty**: when it cannot infer an index column it says so
  and hands you the query that will name it.

## What it reports

| Rule                  | Looks at                                                                                                                       | Severity driven by       | Fix                                                       |
|-----------------------|--------------------------------------------------------------------------------------------------------------------------------|--------------------------|-----------------------------------------------------------|
| `missing-index`       | tables read mostly by sequential scans                                                                                         | rows walked × table size | `CREATE INDEX CONCURRENTLY` on the inferred filter column |
| `unused-index`        | valid, non-constraint indexes with no scans                                                                                    | index size               | `DROP INDEX CONCURRENTLY`                                 |
| `vacuum-debt`         | dead tuples above a ratio and an absolute floor                                                                                | estimated dead bytes     | `VACUUM (ANALYZE)` + autovacuum thresholds                |
| `duplicate-index`     | indexes with the same table, method, keys, predicate and uniqueness, or non-unique btree indexes covered by a wider key prefix | reclaimable size         | drop the redundant twin or covered prefix                 |
| `expensive-statement` | statements with the largest cumulative time                                                                                    | total execution time     | `EXPLAIN (ANALYZE, BUFFERS)` on the real statement        |

A finding looks like this:

```text
 1  CRITICAL  Sequential scans dominate reads on public.orders
      rule missing-index · public.orders

      3.6K sequential scans against 1 index scans over 1.0M live rows. Each scan
      walks the table (60.1 MiB), so roughly 362.5 GiB of reads are full-table
      work an index path could avoid.

      evidence
        sequential scans           3.6K
        sequential scan share      100.0%
        inferred filter column     status

      fix  Index public.orders on (status); it leads the filters of 1.2K calls
           seen in pg_stat_statements.
        CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_orders_status ON public.orders (status);
        · CONCURRENTLY cannot run inside a transaction block and briefly doubles index write cost.
```

## Quick start

```console
nix develop                                  # JDK 21, Mill, scala-cli, scalafmt, scalafix, Postgres
export DATABASE_URL=postgresql://postgres@localhost:5432/app
mill --no-server cli.run                                 # terminal report
mill --no-server cli.run -f markdown -o report.md        # Markdown export
mill --no-server cli.run -m high --fail-on high          # exits 3 when something is that bad
```

Without Nix, use a Mill 1.4 installation and JDK 21.

### Connection

Settings come from flags or the usual libpq environment:

| Flag           | Environment             | Meaning                               |
|----------------|-------------------------|---------------------------------------|
| `-u, --url`    | `DATABASE_URL`, `PGURL` | `postgresql://user:pass@host:5432/db` |
| `--host`       | `PGHOST`                | host, default `localhost`             |
| `--port`       | `PGPORT`                | port, default `5432`                  |
| `-d, --dbname` | `PGDATABASE`            | database, default the user name       |
| `--user`       | `PGUSER`                | user                                  |
|                | `PGPASSWORD`            | password, kept out of `ps`            |
| `--sslmode`    | `PGSSLMODE`             | e.g. `require`, `verify-full`         |

Credentials inside the URL are accepted and moved into driver properties.
`PGPASSWORD` is the supported way to pass a password: a flag would be visible in
`ps` and in shell history.

### Exit codes

| Code | Meaning                                          |
|------|--------------------------------------------------|
| `0`  | report produced, nothing at or above `--fail-on` |
| `1`  | could not connect or read the statistics         |
| `2`  | bad usage                                        |
| `3`  | `--fail-on` was triggered                        |

## Output formats

| Format   | Flag                    | Use                                                       |
|----------|-------------------------|-----------------------------------------------------------|
| Terminal | `-f terminal` (default) | ranked, coloured, one finding at a time                   |
| Markdown | `-f markdown`           | evidence tables and fenced SQL for a ticket or PR         |
| JSON     | `-f json`               | findings with attached plans and fixes for scripts and CI |
| SARIF    | `-f sarif`              | SARIF 2.1.0 findings, logical locations, optional source mapping |

Colour follows the usual convention: `--color` forces it, `--no-color` disables
it, and `NO_COLOR` is honoured. Piped output is plain by default.

`--explain` additionally runs `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` on the
most expensive statements and attaches each parsed plan summary to the matching
`expensive-statement` finding in terminal, Markdown, JSON and SARIF output. Plans are
live measurements from a rolled-back transaction, not snapshot evidence. If an
explained statement has no matching finding, pgtop prints a note on stderr
instead of a separate section. Only read-only statements are explained, inside a
transaction that is rolled back, because `EXPLAIN ANALYZE` executes the
statement.

The JSON report nests an optional `"plan"` object inside each finding that has
one:

```json
{
  "rule": "expensive-statement",
  "plan": {
    "source": "live EXPLAIN (ANALYZE), rolled back; not snapshot evidence",
    "planningMs": 0.4,
    "executionMs": 812.5,
    "slowestNodeType": "Seq Scan",
    "slowestNodeRelation": "orders",
    "slowestNodeMs": 790.0
  }
}
```

There is no top-level `"plans"` array; findings without a plan omit `"plan"`,
and `"slowestNodeRelation"` is `null` when the slowest node has no relation.
Moving plans from the former top-level `"plans"` array into findings is a
breaking change to the JSON report shape: scripts consuming it should pin or
check the `"version"` field (the tool version, currently `0.1.0`) before
upgrading.

## SARIF export

`-f sarif` emits a deterministic SARIF 2.1.0 document for single-run and diff
findings:

```console
pgtop -f sarif -o pgtop.sarif
pgtop -f sarif --sarif-source db/schema.sql --sarif-line 12 -o pgtop.sarif
pgtop diff prod.json prod2.json -f sarif -o regression.sarif
```

The document uses the SARIF 2.1.0 schema
(`https://json.schemastore.org/sarif-2.1.0.json`) and one run whose driver is
`pgtop` at the current tool version. Active rule ids and descriptions come from
the rule registry; rules are deduplicated and sorted by id, and every result
carries `ruleId` and its matching `ruleIndex`. Unknown finding rules fall back to
id-only rule metadata.

| pgtop severity    | SARIF `level` |
|-------------------|---------------|
| `critical`, `high` | `error`       |
| `medium`           | `warning`     |
| `low`, `info`      | `note`        |

The original label stays in `properties.severity`; each result also carries
`weight`, `subject`, `evidence`, and `fix` (`summary`, `sql`, `caveats`) in
`properties`. Attached `--explain` plans appear under `properties.plan` with the
same live-plan caveat as the other formats. Run properties describe the mode:
single runs record `mode`, `database`, `capturedAt`, `minSeverity`, `limit`, and
`warnings`; diff runs record `mode`, `from`, `to`, `window`, `countersReset`,
`databasesDiffer`, `beforeDatabase`, `afterDatabase`, `limit`, and distinct
`warnings`. Single-run SARIF honours `--min-severity` and inherits the default
`--limit` cap of 25 like the other single-run formats. Diff mode emits the window
findings only, in ranked order up to `--limit`. The effective `limit` is
recorded in run properties in both modes.

Output is deterministic: fields have a fixed order, rules are sorted by id,
results stay in ranked order, numbers are locale-independent, colour and width
are ignored, and no wall-clock timestamp is added. `partialFingerprints` carries
`pgtop/v1`, the SHA-256 of `rule + NUL + database + NUL + subject` in UTF-8
(diff uses the after snapshot's database), so the same rule and subject
correlate across runs without depending on severity or evidence.

Results always carry logical database locations: each has one `location`
containing `logicalLocations` with `name`, `fullyQualifiedName`
(`database/subject`), and `kind` (`table`, `index`, `statement`, or `object` for
unknown rules). Those `kind` values are pgtop extensions outside SARIF's
recommended logical-location vocabulary; SARIF 2.1.0 permits any string there.

Snapshots contain no source file or line mapping, so by default pgtop never
fabricates `physicalLocation`, `artifactLocation`, or `region`. Opt in with
`--sarif-source PATH` (and optionally `--sarif-line N`, 1-based) for single-run
or diff SARIF. `PATH` must be a repo-relative URI path; each result then keeps
`logicalLocations` and gains a `physicalLocation` with `artifactLocation.uri` and,
when a line is supplied, `region.startLine`. Every result shares that explicit
mapping because snapshots do not carry per-object source locations. Without
`--sarif-source`, results stay logical-only and lack the file locations that
inline pull-request annotations require, so pgtop does not claim GitHub
pull-request annotations for that mode.

Fixes stay runnable: the SQL is in `properties.fix.sql` and the fenced SQL,
summary, and caveats are in `message.markdown` (with a plain-text version in
`message.text`). SARIF's `fixes`/`artifactChanges` describe source-file edits
and are intentionally omitted because database SQL has no source artifact to
change.

To upload the report in GitHub Actions, grant `security-events: write` and
`contents: read` and use the code scanning upload action. Supply
`--sarif-source` with a repository-relative path when you want GitHub to have a
`physicalLocation` for inline pull-request annotations. The repository CI has no
database or snapshot, so it does not upload a report itself:

```yaml
permissions:
  contents: read
  security-events: write

steps:
  - name: Generate SARIF
    run: pgtop -f sarif --sarif-source db/schema.sql --sarif-line 1 -o pgtop.sarif
    env:
      DATABASE_URL: ${{ secrets.DATABASE_URL }}
  - name: Upload SARIF
    uses: github/codeql-action/upload-sarif@v3
    with:
      sarif_file: pgtop.sarif
```

## Snapshots and diffing

The single-shot report answers "what is wrong now". To answer "is this
regressing", save snapshots and diff them:

```console
pgtop save prod.json -u postgresql://app@db.example.com:5432/app
# ... a day, a deploy, a traffic spike ...
pgtop save prod2.json -u postgresql://app@db.example.com:5432/app
pgtop diff prod.json prod2.json
pgtop diff prod.json prod2.json -f markdown -o regression.md
```

`diff` pairs the two files by capture time, whichever order they come in,
turns cumulative counters into deltas and per-hour rates over the window, and
reports:

- **Scan traffic**: tables ranked by scan growth per hour, with dead-tuple and
  write movement alongside.
- **Indexes untouched in the window**: existed before, still valid, and not one
  scan or tuple read since. That is the honest `unused-index`: unused *since
  this snapshot*, not since an unknown reset.
- **Objects created or dropped** during the window.
- **Statements**, ranked by added execution time, with calls, rows and temp
  spill.
The diff also runs the window rules: `unused-index` and `missing-index` take a
diff as input. An untouched index and a table whose sequential scans grow
become findings with the same rule ids as the single-run report, so severity,
evidence and ranking stay comparable across runs.

A `pg_stat_reset()` between the two captures is detected and flagged, because
the deltas then undercount; so are mismatched databases. The files are JSON with
a `format` and `version` envelope, readable with `jq`, and carry the counters
exactly as collected, so a later pgtop can re-run rules over an old snapshot:

```console
$ jq -r '.capturedAt, (.tables | length)' prod.json
2026-11-22T09:41:02.117Z
14
```

Through Mill, the commands are `mill cli.run -- save prod.json …` and
`mill cli.run -- diff prod.json prod2.json`.

## How the rules decide

Thresholds live in `pgtop.heuristics.Thresholds` and default to conservative
values: a finding that cannot be justified from the snapshot is not printed.

| Rule                  | Fires when                                                                                                                            | Default                                |
|-----------------------|---------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------|
| `missing-index`       | `seq_scan ≥ N`, `n_live_tup ≥ M`, `seq_scan ≥ R × idx_scan`                                                                           | 1000 scans, 10K rows, 10×              |
| `unused-index`        | `idx_scan ≤ N`, size ≥ B, not constraint-backed, valid                                                                                | 50 scans, 4 MiB                        |
| `vacuum-debt`         | `n_dead_tup ≥ N` and dead ratio ≥ R                                                                                                   | 1000 tuples, 10%                       |
| `duplicate-index`     | two valid indexes share table, method, keys, predicate, uniqueness, or a non-unique btree index is a strict key prefix of a wider one | exact or prefix match, valid, size ≥ B |
| `expensive-statement` | cumulative time ≥ T, top K                                                                                                            | 60 s, top 5                            |

The missing-index rule infers a candidate column by scanning `pg_stat_statements`
for statements touching the table and reading the shape
`column <op> <parameter|literal>` inside `WHERE`. That is deliberately narrow: a
SQL parser is out of scope, and inventing a column would be worse than asking you
to look. When no column can be inferred the fix becomes the diagnostic query that
lists the offending statements.

## Architecture

```txt
core/        snapshot, tables, indexes, statements, findings, severity, suggested fixes, diff selection
collector/   JDBC reads of pg_stat_statements, pg_stat_user_tables, pg_stat_user_indexes; column names
heuristics/  pure rules, a registry, query-shape inference
explain/     optional EXPLAIN (ANALYZE, FORMAT JSON) runner, parsed with circe
store/       snapshot files: versioned JSON, circe codecs
report/      terminal, Markdown, JSON and SARIF rendering
cli/         argument parsing, wiring, exit codes
itest/       integration test against a throwaway PostgreSQL
```

`moduleDeps` makes the layering a compile-time fact:

```txt
core  ←  collector        collector never mentions findings
core  ←  heuristics       pure, no IO, no JDBC
core  ←  report           pure, no terminal state, no JDBC
core  ←  store            snapshot files: JSON codecs, no JDBC
core  ←  collector ← explain
all of the above ← cli
```

Two consequences that keep the code honest: heuristics cannot accidentally query
the database, and the renderers cannot accidentally decide what matters.

## Build and tooling

- **Mill 1.3, not sbt.** One `build.mill` in plain Scala, no plugin resolution and
  no `project/` directory. `moduleDeps` states the layering in one place, and the
    lint tasks are ordinary methods. For a single CLI with seven internal layers,
  sbt's plugin ecosystem and publishing conventions buy nothing.
- **Scala 3.7** with `-Werror`, `-Wunused:all` and `-Xsemanticdb`: a warning fails
  the build.
- **scalafmt 3.11** for formatting and **scalafix 0.14** with `OrganizeImports`
  and `DisableSyntax` (no `var`, `throw`, `null`, `return`). Both run from
  `mill lint.check`.
- **Nix flake (flake-parts)** for the dev shell, the CLI launcher and the gate.

## Flake outputs

| Output              | What it is                                                                |
|---------------------|---------------------------------------------------------------------------|
| `devShells.default` | JDK 21, Mill, scala-cli, scalafmt, scalafix 0.14, coursier, PostgreSQL 17 |
| `packages.default`  | `pgtop` launcher, builds into `~/.cache/pgtop` on first use               |
| `apps.default`      | same as `nix run . -- …`                                                  |
| `apps.check`        | `lint.check` + unit tests with the dev shell toolchain                    |
| `apps.integration`  | the testcontainers suite, needs Docker                                    |

The gate runs as an app rather than a `checks` derivation: Mill resolves Maven
dependencies and fetches its own JDK at build time, and a sandboxed Nix build has
neither a dependency lock nor that JDK. `nix flake check` validates the flake
outputs; `nix run .#check` runs the gate.

## Quality gates

```console
mill lint.check          # scalafmt --test + scalafix --check
bash scripts/test       # 146 unit tests: core, collector, heuristics, explain, report, store, cli
mill itest.test          # 8 integration tests against postgres:17-alpine
nix run .#check          # the same gate through the flake
```

| Suite             | Tests | Covers                                                                                                 |
|-------------------|-------|--------------------------------------------------------------------------------------------------------|
| `core.test`       | 23    | severity ordering, ranking, plan attachment, formatting, signatures, prefix coverage, snapshot diffing |
| `collector.test`  | 8     | connection URLs, credentials, libpq environment                                                        |
| `heuristics.test` | 53    | every rule against fixture snapshots, registry, query shapes                                           |
| `explain.test`    | 3     | plan JSON parsing, exclusive node time                                                                 |
| `report.test`     | 38    | terminal, Markdown, JSON and SARIF rendering, attached plans, limits, severity, diff view               |
| `store.test`      | 8     | JSON round-trip, envelope checks, refusal paths, file IO                                               |
| `cli.test`        | 13    | argument parsing for run, save and diff, including SARIF                                                |
| `itest.test`      | 8     | collection, findings, prefix coverage, rendering, EXPLAIN, snapshot files, diff CLI                    |

GitHub Actions runs both gates on every push and pull request: `ci.yml` runs the
seven unit suites and the testcontainers integration test, `lint.yml` runs
`mill lint.check`. The badges at the top of this file report their status.

## Requirements

- PostgreSQL 12 or newer (`indnkeyatts` in `pg_index`).
- `pg_stat_statements` for the statement-level rules. Without it, `pgtop` still
  reports table and index findings and says so in a note.
- A role that can read `pg_stat_activity` and the statistics views; `pg_monitor`
  is enough on a managed instance.

## Limitations

- The missing-index rule infers a single leading filter column and only from
  `column <op> value` shapes. Anything more elaborate becomes a diagnostic query.
- Counters are cumulative since the last `pg_stat_reset()`; the report prints the
  reset time so the numbers can be judged.
- Prefix coverage is reported only for valid non-unique btree indexes whose
  relation, predicate, INCLUDE columns and normalized per-column key descriptors
  (expression, ordering, null ordering, opclass, collation) match. Unique indexes
  are never reported as prefix-covered; exact unique duplicates remain part of
  the exact-signature check. Storage parameters and tablespaces are not collected,
  so verify them before dropping a reported index if the two differ.
- `EXPLAIN` needs literal statements; parameterised queries are skipped and noted.
- `pgtop diff` pairs statements by `queryid`: the same statement text run by
  different users merges into one entry, and a table dropped and recreated
  under its old name restarts its counters.

## License

GPL-3.0. See [LICENSE](LICENSE).
