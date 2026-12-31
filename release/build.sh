#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?release version required}
jre=${2:?extracted JRE path required}
case "$(uname -m)" in x86_64|aarch64) arch=$(uname -m);; *) exit 2;; esac
out="$PWD/target/release"
mkdir -p "$out/$version"
stage=$(mktemp -d "$out/.build.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
mkdir "$stage/lib"
IFS=: read -r -a paths <<<"$(clojure -Spath)"
for i in "${!paths[@]}"; do
    path=${paths[i]}
    if [[ -d "$path" ]]; then
        cp -R "$path" "$stage/lib/$i"
    else
        cp "$path" "$stage/lib/$i.jar"
    fi
done
cp -R "$jre" "$stage/jre"
# Meander enables reflection warnings in its ClojureScript value helper.
# Compile just that namespace here so startup never has to compile it.
mkdir "$stage/lib/aot"
printf -v jars '%s:' "$stage"/lib/*.jar
"$stage/jre/bin/java" -Dclojure.compile.path="$stage/lib/aot" -cp "${jars%:}" \
    clojure.main -e "(require 'clojure.core.specs.alpha 'clojure.walk 'clojure.zip)
                     (compile 'meander.util.epsilon)"
cp release/{lain,install.sh} "$stage/"
chmod +x "$stage/lain"
cp -R examples doc "$stage/"
cp README.md LICENSE THIRD_PARTY_NOTICES.md "$stage/"
printf '%s\n' "$version" > "$stage/VERSION"
{ git rev-parse HEAD; cat deps.edn; cat "$stage/jre/release"; } > "$stage/BUILD-INFO"
[[ $("$stage/lain" --self-check) == "$version" ]]
asset="lain-$version-linux-$arch.tar.gz"
tar -czf "$out/$version/$asset" -C "$stage" .
(cd "$out/$version"; sha256sum "$asset" > "$asset.sha256")
cp "$stage/install.sh" "$out/$version/install.sh"
