#!/usr/bin/env bash
set -euo pipefail
version=${1:-}
[[ $version =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.-]+)?$ ]] || {
    echo 'Usage: bash install.sh VERSION (for example v0.1.0-alpha.1)' >&2
    exit 2
}
case "$(uname -s):$(uname -m)" in
    Linux:x86_64) arch=x86_64 ;;
    Linux:aarch64|Linux:arm64) arch=aarch64 ;;
    *) echo 'Lain requires Linux x86_64 or ARM64' >&2; exit 1 ;;
esac
base=${LAIN_RELEASE_BASE:-https://github.com/Semi-0/lain-runtime-clojure/releases/download}
data=${XDG_DATA_HOME:-"$HOME/.local/share"}/lain
bin="$HOME/.local/bin"
mkdir -p "$data/versions" "$bin"
exec 9>"$data/install.lock"
flock 9
stage=$(mktemp -d "$data/.install.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
asset="lain-$version-linux-$arch.tar.gz"
fetch() {
    curl --fail --show-error --silent --location --retry 2 "$base/$version/$1" -o "$stage/$1"
}
target="$data/versions/$version"
if [[ ! -x "$target/lain" ]]; then
    fetch "$asset"
    fetch "$asset.sha256"
    digest=$(cut -d ' ' -f1 "$stage/$asset.sha256")
    [[ $digest =~ ^[0-9a-fA-F]{64}$ ]]
    printf '%s  %s\n' "$digest" "$stage/$asset" | sha256sum --check --status
    mkdir "$stage/install"
    tar -xzf "$stage/$asset" --no-same-owner --no-same-permissions -C "$stage/install"
    [[ $("$stage/install/lain" --self-check) == "$version" ]]
    mv -T -- "$stage/install" "$target"
fi
[[ $("$target/lain" --version) == "$version" ]]
if [[ -e "$bin/lain" || -L "$bin/lain" ]]; then
    linked=$(readlink "$bin/lain") || { echo "$bin/lain is already occupied" >&2; exit 1; }
    [[ $linked == "$data/versions/"* ]] || { echo "$bin/lain is already occupied" >&2; exit 1; }
fi
temp_link=$(mktemp "$bin/.lain.XXXXXXXX")
rm -- "$temp_link"
ln -s -- "$target/lain" "$temp_link"
mv -Tf -- "$temp_link" "$bin/lain"
login="$HOME/.profile"
for file in "$HOME/.bash_profile" "$HOME/.bash_login"; do
    if [[ -f $file ]]; then login=$file; break; fi
done
for file in "$login" "$HOME/.bashrc"; do
    if ! grep -Fqs '# Lain executable path' "$file"; then
        cat >>"$file" <<'PATH_SETUP'

# Lain executable path
case ":$PATH:" in
    *":$HOME/.local/bin:"*) ;;
    *) export PATH="$HOME/.local/bin:$PATH" ;;
esac
PATH_SETUP
    fi
done
printf 'Installed Lain %s. Open a new Bash shell or run:\n' "$version"
printf '%s\n' 'export PATH="$HOME/.local/bin:$PATH"'
