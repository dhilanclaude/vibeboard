#!/usr/bin/env bash
# Extends app/src/test/resources/setting_keys_published.tsv, the list SettingKeyStabilityTest guards: every preference key that a published build reads, with its stored form.
#   tools/published-setting-keys.sh add LABEL REF     LABEL: the release name (0.3.3-rc1); REF: its tag or commit. Checks the release out in a scratch worktree, runs
#                                                     the dump test there (it needs only SettingsBlock, which every release has) and merges the keys into the list.
#   tools/published-setting-keys.sh apkcheck LABEL APK  checks that every key listed for LABEL appears as a string in the release APK's code (needs unzip and strings).
# Run it on a build machine (it starts Gradle: JAVA_HOME and ANDROID_HOME as for any build). One release takes a few minutes; run `add` once per release, then commit the list.
set -euo pipefail
export LC_ALL=C
ROOT=$(git rev-parse --show-toplevel)
LIST=$ROOT/app/src/test/resources/setting_keys_published.tsv
HEAD_COMMENTS='# Every preference key that a published build reads: key, type (bool int long float string choice none), the stored strings of a choice, the releases that read it in this form.
# A key that differs between releases has one row per form. Written by tools/published-setting-keys.sh; guarded by SettingKeyStabilityTest. Never edit by hand.'
cmd=${1:-}; label=${2:-}; ref=${3:-}
case $cmd in
add)
  [ -n "$label" ] && [ -n "$ref" ] || { echo "usage: $0 add LABEL REF" >&2; exit 2; }
  tmp=$(mktemp -d); wt=$tmp/wt; dump=$tmp/dump.tsv
  trap 'git -C "$ROOT" worktree remove --force "$wt" >/dev/null 2>&1 || true; rm -rf "$tmp"' EXIT
  git -C "$ROOT" worktree add -q --detach "$wt" "$ref"
  [ -n "${VB_LLAMA_REFERENCE:-}" ] && git -C "$wt" submodule update -q --init --reference "$VB_LLAMA_REFERENCE" third_party/llama.cpp || true
  mkdir -p "$wt/app/src/test/java/dev/vibeboard/settings"
  cp "$ROOT/app/src/test/java/dev/vibeboard/settings/SettingKeyForms.kt" "$wt/app/src/test/java/dev/vibeboard/settings/"
  (cd "$wt" && VB_KEYS_OUT=$dump ./gradlew -q --console=plain -Dorg.gradle.jvmargs="${VB_GRADLE_JVMARGS:--Xmx6g}" :app:testDebugUnitTest --tests dev.vibeboard.settings.SettingKeysDump)
  [ -s "$dump" ] || { echo "the dump test wrote nothing for $ref" >&2; exit 1; }
  echo "$ref reads $(wc -l < "$dump") keys"
  {
    echo "$HEAD_COMMENTS"
    {
      [ -f "$LIST" ] && grep -v '^#' "$LIST" | grep -v '^$' || true
      awk -F'\t' -v l="$label" '{ print $1 "\t" $2 "\t" $3 "\t" l }' "$dump"
    } | awk -F'\t' '{
        k = $1 "\t" $2 "\t" $3; n = split($4, a, ",")
        for (i = 1; i <= n; i++) if (!((k SUBSEP a[i]) in s)) { s[k SUBSEP a[i]] = 1; if (k in seen) seen[k] = seen[k] "," a[i]; else seen[k] = a[i] }
      } END { for (k in seen) print k "\t" seen[k] }' | sort -t "$(printf '\t')" -k1,1 -k2,2 -k3,3
  } > "$LIST.new"
  mv "$LIST.new" "$LIST"
  echo "$LIST now has $(grep -vc '^#' "$LIST") rows"
  ;;
apkcheck)
  apk=$ref
  [ -n "$label" ] && [ -f "$apk" ] || { echo "usage: $0 apkcheck LABEL APK" >&2; exit 2; }
  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  unzip -p "$apk" 'classes*.dex' > "$tmp/dex"
  awk -F'\t' -v l="$label" '!/^#/ && NF { n = split($4, a, ","); for (i = 1; i <= n; i++) if (a[i] == l) print $1 }' "$LIST" | sort -u > "$tmp/keys"
  : > "$tmp/missing"
  while read -r k; do grep -aqP -- "${k}\x00" "$tmp/dex" || echo "$k" >> "$tmp/missing"; done < "$tmp/keys"
  echo "$label: $(wc -l < "$tmp/keys") keys listed, $(wc -l < "$tmp/missing") not found as a string in the APK"
  head -20 "$tmp/missing"
  ;;
*) echo "usage: $0 add LABEL REF | apkcheck LABEL APK" >&2; exit 2 ;;
esac
