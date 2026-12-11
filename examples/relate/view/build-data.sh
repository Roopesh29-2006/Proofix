#!/usr/bin/env bash
# Asks Relate the queries in queries/ and writes data.json and data.js for index.html.
# Each query's rows are copied exactly as Relate returned them. Needs relate on the PATH.
# Usage: bash examples/relate/view/build-data.sh [output folder]
set -euo pipefail
view="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
out="${1:-$view}"
json='{'
sep=''
for file in "$view"/queries/*.cypher; do
  name="$(basename "$file" .cypher)"
  # --max-rows 0: without it Relate returns only the first 100 rows.
  answer="$(relate query --json --read-only --max-rows 0 -d "$view/../quickcart.rl" < "$file" | tr -d '\r')"
  case "$answer" in
    '{"data":['*',"timings":'*) ;;
    *) echo "unexpected answer from relate for $name" >&2; exit 1 ;;
  esac
  rows="${answer#'{"data":'}"
  rows="${rows%',"timings":'*}"
  # The query text as a JSON string: escape \ and ", join the lines with \n.
  text="$(tr -d '\r' < "$file" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' | awk 'NR > 1 { printf "\\n" } { printf "%s", $0 }')"
  json="$json$sep"$'\n'"\"$name\":{\"cypher\":\"$text\",\"rows\":$rows}"
  sep=','
done
json="$json"$'\n}'
printf '%s\n' "$json" > "$out/data.json"
printf 'window.GRAPH_VIEW_DATA =\n%s;\n' "$json" > "$out/data.js"
echo "wrote data.json and data.js"
