# Contributing to pgtop

## Setup

Use the Nix flake:

```console
nix develop
```

The shell provides JDK 21, Mill, scalafmt, scalafix, coursier and PostgreSQL 17.
Without Nix, install Mill 1.3 and JDK 21.

## Build and test

```console
mill __.compile                       # compile every module
mill core.test collector.test heuristics.test report.test store.test cli.test
mill itest.test                       # integration suite; needs Docker
mill lint.check                       # CI gate: scalafmt --test and scalafix --check
mill lint.fmt                         # apply formatting
mill lint.fix                         # apply lint fixes
mill cli.run -- --help                # run the CLI
```

Run `mill lint.check` and the unit suites before you push. Run `mill itest.test`
when Docker is available.

## Nix workflow

- `nix develop` opens the pinned toolchain. The shell prints the common commands.
- `nix run .#check` runs `lint.check` and the unit suites.
- `nix run .#integration` runs the integration suite.
- `nix build` builds the `pgtop` launcher.

## Code style

- Run `mill lint.fmt` after edits. scalafmt uses 120 columns and a 2-space indent.
- scalafix blocks `var`, `throw`, `null` and `return`. Do not fight it.
- Use `match` with guards to select a value or a branch. Do not write `if`/`else if`
  chains for that. Use `core/src/pgtop/domain/Format.scala` as the reference:

```scala
def window(value: Duration): String = value.toSeconds match
  case seconds if seconds >= 86_400 => ...
  case seconds if seconds >= 3_600 => ...
  case seconds => ...
```

- Keep functions small and names concrete. The compiler runs with `-Werror` and
  `-Wunused:all`; a warning fails the build.
- Keep the module layering. `core` has no dependencies. `heuristics` and `report`
  are pure. Only `collector`, `store` and `cli` touch the outside world.

## Commits

- Write one subject line in the imperative. Explain the why in the body.
- Sign each commit. The repository identity uses SSH signing
  (`commit.gpgsign = true`).
- Do not mix unrelated changes in one commit.

## Roadmap

Near-term items:

1. Prefix-covered duplicate detection: report `(a)` when `(a, b)` exists.
2. Fold `--explain` output into the statement findings.
3. SARIF export so findings annotate a pull request.

The final result is one binary. It answers "what is wrong now" from one
snapshot and "is this regressing" from two. It prints ranked findings with fixes
you can paste into `psql`. It does not invent numbers.
