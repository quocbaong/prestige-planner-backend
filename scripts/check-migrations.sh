#!/bin/sh
# Fail when one service has two Flyway migrations with the same version.
#
# Flyway refuses to start in that case ("Found more than one migration with version N"), and
# the service then never becomes healthy. Two branches that each add the next free number
# merge cleanly in git, so nothing else catches it before the deploy.
#
#   sh scripts/check-migrations.sh        run from anywhere; CI runs it before building images
set -eu
cd "$(dirname "$0")/.."

status=0
for dir in */src/main/resources/db/migration; do
  [ -d "$dir" ] || continue
  # Versioned migrations only (V<version>__<description>.sql); repeatable R__ files carry no version.
  # Flyway reads "1.1", "1_1" and "01.1" as the same version, so normalise before comparing:
  # split on . and _, drop leading zeros, drop trailing zero parts.
  dupes="$(find "$dir" -type f -name 'V*__*.sql' | while read -r file; do
      name="$(basename "$file")"
      version="${name#V}"; version="${version%%__*}"
      key="$(printf '%s' "$version" | tr '_' '.' | awk -F. '{
          n = NF; while (n > 1 && $n + 0 == 0) n--
          out = ""; for (i = 1; i <= n; i++) out = out (i > 1 ? "." : "") ($i + 0)
          print out }')"
      printf '%s %s\n' "$key" "$name"
    done | sort | awk '
      { names[$1] = ($1 in names) ? names[$1] ", " $2 : $2; count[$1]++ }
      END { for (k in count) if (count[k] > 1) printf "  version %s: %s\n", k, names[k] }')"
  if [ -n "$dupes" ]; then
    echo "Duplicate Flyway migration versions in $dir:" >&2
    echo "$dupes" >&2
    status=1
  fi
done

if [ "$status" -ne 0 ]; then
  echo "Rename the newer file to the next free version (never renumber one that is already deployed)." >&2
  exit 1
fi
echo "Flyway migration versions are unique."
