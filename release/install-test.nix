{ pkgs
, releaseAssets
, previousVersion
, candidateVersion
}:
let
  assets = builtins.path { path = releaseAssets; name = "lain-release-assets"; };
  installer = pkgs.writeShellScript "lain-vm-install" ''
    export LAIN_RELEASE_BASE="file://${assets}"
    exec ${pkgs.bash}/bin/bash "${assets}/${candidateVersion}/install.sh" "$@"
  '';
  smoke = pkgs.writeShellScript "lain-vm-smoke" ''
    set -euo pipefail
    test "$(lain version)" = "$(lain --version)"
    lain help > "$HOME/help"
    lain --help | cmp - "$HOME/help"
    lain -h | cmp - "$HOME/help"
    grep -F 'lain run FILE' "$HOME/help"
    grep -F '(session:help)' "$HOME/help"
    examples="$HOME/.local/share/lain/versions/${candidateVersion}/examples"
    grep -F 'lain:ddb' "$HOME/help"
    timeout 900 lain run "$examples/choose.lain" < /dev/null > "$HOME/answer"
    grep -Fx '15' "$HOME/answer"
    grep -Fx '[[shift ten 1]]' "$HOME/answer"
    cp "$examples/hello.lain" "$HOME/hello.lain"
    : > "$HOME/output"
    {
      for ((second = 0; second < 600; second++)); do
        if grep -Fxq ' [source: clock-1, timestamp: 1, premises: clock-1-enabled]' "$HOME/output"; then
          printf '%s\n' '(session:pause)' '(session:export-topology "topology.edn")' '(session:resume)' '(session:quit)'
          exit 0
        fi
        sleep 1
      done
      printf '%s\n' '(session:quit)'
      exit 1
    } | lain run "$HOME/hello.lain" > "$HOME/output"
    printf '%s\n' '(define answer 41)' '(+ answer 1)' '(empty-list? (list 1))' \
      '(define done (empty-list? tail))' '(define tail (list))' 'done' \
      '(define a 1)' '(define a 2)' \
      '(console:out a)' '(contradiction? a)' '(session:quit)' \
      | timeout 600 lain > "$HOME/repl-output" 2> "$HOME/repl-log"
    cat "$HOME/repl-log" >&2
    if grep -Fq 'Reflection warning' "$HOME/repl-log"; then exit 1; fi
    printf '%s\n' '42' 'false' 'true' 'Contradiction in a' '  1' '  2' 'true' | diff -u - "$HOME/repl-output"
  '';
in
pkgs.testers.runNixOSTest {
  name = "lain-clean-install";
  requiredFeatures.kvm = false;
  nodes.machine = { pkgs, ... }: {
    virtualisation.cores = 2;
    virtualisation.memorySize = 2048;
    # Bound startup overhead under software CPU emulation.
    environment.variables.JAVA_TOOL_OPTIONS = "-XX:ActiveProcessorCount=2 -XX:TieredStopAtLevel=1";
    environment.systemPackages = with pkgs; [ bash curl gnutar gzip coreutils diffutils util-linux ];
    programs.nix-ld.enable = true;
    users.users.reader = {
      isNormalUser = true;
      shell = pkgs.bashInteractive;
    };
  };
  testScript = ''
    machine.wait_for_unit("multi-user.target")
    machine.succeed("su - reader -c 'test -z \"$(command -v java)\"'")
    machine.succeed("su - reader -c '${installer} ${previousVersion}'")
    machine.succeed("su - reader -c 'lain --version' | grep -Fx ${pkgs.lib.escapeShellArg previousVersion}")
    machine.succeed("su - reader -c 'cp ~/.local/share/lain/versions/${previousVersion}/examples/hello.lain ~/existing-project.lain'")
    machine.succeed("su - reader -c 'export LAIN_RELEASE_BASE=file://${assets}; lain update ${candidateVersion}'")
    machine.succeed("su - reader -c 'lain --version' | grep -Fx ${pkgs.lib.escapeShellArg candidateVersion}")
    machine.succeed("su - reader -c 'cmp ~/existing-project.lain ~/.local/share/lain/versions/${previousVersion}/examples/hello.lain'")
    machine.succeed("su - reader -c '${smoke}'")
    machine.succeed("grep -F \"let's all love lain\" /home/reader/output")
    machine.succeed("grep -E '^ \\[source:' /home/reader/output")
    machine.succeed("grep -F '{:nodes [' /home/reader/topology.edn")
    machine.succeed("grep -Fx '42' /home/reader/repl-output")
    machine.succeed("mkdir -p /tmp/bad-assets/v999.0.0")
    machine.succeed("arch=$(uname -m); asset=/tmp/bad-assets/v999.0.0/lain-v999.0.0-linux-$arch.tar.gz; cp ${assets}/${candidateVersion}/lain-${candidateVersion}-linux-$arch.tar.gz \"$asset\"; sha256sum \"$asset\" > \"$asset.sha256\"; echo corrupt >> \"$asset\"")
    machine.fail("su - reader -c 'export LAIN_RELEASE_BASE=file:///tmp/bad-assets; lain update v999.0.0'")
    machine.succeed("su - reader -c 'lain --version' | grep -Fx ${pkgs.lib.escapeShellArg candidateVersion}")
  '';
}
