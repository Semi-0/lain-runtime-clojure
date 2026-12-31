#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?release version required}
jre=${2:?extracted JRE path required}
case "$(uname -s):$(uname -m)" in
    Linux:x86_64|Linux:aarch64) platform=linux-$(uname -m); sha256=(sha256sum) ;;
    Darwin:arm64) platform=macos-arm64; sha256=(shasum -a 256) ;;
    *) echo "Unsupported build host" >&2; exit 2 ;;
esac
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
if [[ $platform == macos-arm64 ]]; then
    # Keep the signed bundle intact. The launcher uses jre/bin/java on every OS.
    cp -R "$jre" "$stage/temurin.jre"
    ln -s temurin.jre/Contents/Home "$stage/jre"
    export COPYFILE_DISABLE=1
else
    cp -R "$jre" "$stage/jre"
fi
cp release/{lain,install.sh} "$stage/"
chmod +x "$stage/lain"
cp -R examples doc "$stage/"
cp README.md LICENSE THIRD_PARTY_NOTICES.md "$stage/"
printf '%s\n' "$version" > "$stage/VERSION"
{ git rev-parse HEAD; cat deps.edn; cat "$stage/jre/release"; } > "$stage/BUILD-INFO"
[[ $("$stage/lain" --self-check) == "$version" ]]
asset="lain-$version-$platform.tar.gz"
tar -czf "$out/$version/$asset" -C "$stage" .
(cd "$out/$version"; "${sha256[@]}" "$asset" > "$asset.sha256")
cp "$stage/install.sh" "$out/$version/install.sh"
