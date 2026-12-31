#!/usr/bin/env bash
set -euo pipefail
version=${1:-}
[[ $version =~ ^v[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.-]+)?$ ]] || {
    echo 'Usage: bash install.sh VERSION (for example v0.1.0-alpha.2)' >&2
    exit 2
}
base=${LAIN_RELEASE_BASE:-https://github.com/Semi-0/lain-lang/releases/download}
data=${XDG_DATA_HOME:-"$HOME/.local/share"}/lain
bin="$HOME/.local/bin"
case "$(uname -s):$(uname -m)" in
    Linux:x86_64) platform=linux-x86_64 ;;
    Linux:aarch64|Linux:arm64) platform=linux-aarch64 ;;
    Darwin:arm64) platform=macos-arm64 ;;
    *) echo 'Lain requires Linux x86_64, Linux ARM64 or Apple silicon' >&2; exit 1 ;;
esac
mkdir -p "$data/versions" "$bin"
stage=$(mktemp -d "$data/.install.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
if [[ $platform == macos-arm64 ]]; then
    sha256=(shasum -a 256)
    move=(mv -fh)
    shlock -p "$$" -f "$data/install.pid" || { echo "Another install is active" >&2; exit 1; }
    trap 'rm -f "$data/install.pid"; rm -rf -- "$stage"' EXIT
else
    sha256=(sha256sum)
    move=(mv -Tf --)
    exec 9>"$data/install.lock"
    flock 9
fi
asset="lain-$version-$platform.tar.gz"
fetch() {
    curl --fail --show-error --silent --location --retry 2 "$base/$version/$1" -o "$stage/$1"
}
target="$data/versions/$version"
if [[ ! -x "$target/lain" ]]; then
    fetch "$asset"
    fetch "$asset.sha256"
    digest=$(cut -d ' ' -f1 "$stage/$asset.sha256")
    [[ $digest =~ ^[0-9a-fA-F]{64}$ ]]
    printf '%s  %s\n' "$digest" "$stage/$asset" | "${sha256[@]}" --check --status
    mkdir "$stage/install"
    tar -xzf "$stage/$asset" --no-same-owner --no-same-permissions -C "$stage/install"
    [[ $("$stage/install/lain" --self-check) == "$version" ]]
    "${move[@]}" "$stage/install" "$target"
fi
[[ $("$target/lain" --version) == "$version" ]]
if [[ -e "$bin/lain" || -L "$bin/lain" ]]; then
    linked=$(readlink "$bin/lain") || { echo "$bin/lain is already occupied" >&2; exit 1; }
    [[ $linked == "$data/versions/"* ]] || { echo "$bin/lain is already occupied" >&2; exit 1; }
fi
temp_link=$(mktemp "$bin/.lain.XXXXXXXX")
rm -- "$temp_link"
ln -s -- "$target/lain" "$temp_link"
"${move[@]}" "$temp_link" "$bin/lain"
login="$HOME/.profile"
for file in "$HOME/.bash_profile" "$HOME/.bash_login"; do
    if [[ -f $file ]]; then login=$file; break; fi
done
profiles=("$login" "$HOME/.bashrc")
if [[ $platform == macos-arm64 ]]; then
    profiles+=("$HOME/.zprofile" "$HOME/.zshrc")
fi
for file in "${profiles[@]}"; do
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
printf 'Installed Lain %s. Open a new shell or run:\n' "$version"
printf '%s\n' 'export PATH="$HOME/.local/bin:$PATH"'
