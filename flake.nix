{
  description = "pgtop — PostgreSQL workload advisor that emits ranked, actionable findings";

  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/nixos-unstable";
    flake-parts.url = "github:hercules-ci/flake-parts";
  };

  outputs = inputs:
    inputs.flake-parts.lib.mkFlake {inherit inputs;} {
      # Use the systems flake itself exposes, so the list is not repeated here.
      systems = inputs.nixpkgs.lib.systems.flakeExposed;

      perSystem = {
        pkgs,
        lib,
        ...
      }: let
        jdk = pkgs.jdk21_headless;

        # Source tree without build artefacts, used by the package and the apps.
        projectSource = lib.cleanSourceWith {
          src = ./.;
          filter = path: type: let
            base = baseNameOf (toString path);
          in
            !(builtins.elem base ["out" ".git" ".bsp" ".bloop" ".metals" "result"]);
        };

        tools = [
          jdk
          pkgs.mill
          pkgs.coursier
          pkgs.git
          pkgs.cacert
          pkgs.alejandra
          pkgs.actionlint
        ];

        # A launcher that runs the CLI through Mill, keeping the build in the
        # user's cache because a Nix store path is read-only.
        pgtop = pkgs.writeShellApplication {
          name = "pgtop";
          runtimeInputs = [jdk pkgs.mill];
          text = ''
            export JAVA_HOME=${jdk}
            cache="''${XDG_CACHE_HOME:-$HOME/.cache}/pgtop"
            marker="$cache/${baseNameOf (toString projectSource)}"
            mkdir -p "$cache"
            if [ ! -e "$marker" ]; then
              rm -rf "$cache/src"
              cp -r ${projectSource} "$cache/src"
              touch "$marker"
            fi
            cd "$cache/src"
            exec mill --no-server -i cli.run -- "$@"
          '';
        };

        # The quality gate needs Maven Central and none of it can be vendored
        # without a dependency lock, so it runs from a writable copy of the
        # project tree with the dev shell toolchain.
        gate = name: commands:
          pkgs.writeShellApplication {
            inherit name;
            runtimeInputs = tools;
            text = ''
              export JAVA_HOME=${jdk}
              work="$(mktemp -d)"
              trap 'rm -rf "$work"' EXIT
              cp -r ${projectSource}/. "$work"
              chmod -R u+w "$work"
              cd "$work"
              ${commands}
            '';
          };
      in {
        devShells.default = pkgs.mkShell {
          name = "pgtop";
          packages = tools ++ [pkgs.scala-cli pkgs.postgresql_17];
          JAVA_HOME = "${jdk}";
          shellHook = ''
            echo "pgtop dev shell (JDK 21, Mill $(mill --version 2>/dev/null | tail -1))"
            echo "  mill __.compile        compile everything"
            echo "  mill lint.check        scalafmt --test + scalafix --check"
            echo "  bash scripts/test      all unit tests, one module at a time"
            echo "  mill itest.test        integration test against a throwaway Postgres (needs Docker)"
            echo "  nix fmt                format Nix files"
            echo "  mill cli.run -- --help run the CLI"
          '';
        };

        packages = {
          default = pgtop;
          inherit pgtop;
        };

        apps = {
          default = {
            type = "app";
            program = "${pgtop}/bin/pgtop";
          };
          check = {
            type = "app";
            program = "${gate "pgtop-check" ''
              mill --no-server lint.check
              bash scripts/test
            ''}/bin/pgtop-check";
          };
          integration = {
            type = "app";
            program = "${gate "pgtop-integration" ''
              mill --no-server itest.test
            ''}/bin/pgtop-integration";
          };
        };

        formatter = pkgs.alejandra;
      };
    };
}
