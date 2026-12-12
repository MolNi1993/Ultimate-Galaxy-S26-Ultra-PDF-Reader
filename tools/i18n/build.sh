#!/bin/bash
# usage: build.sh <project root> <work dir> <lang...>   merge translations, fix cross references, write assets
P="$1"; W="$2"; shift 2
D="$(dirname "$0")"
for L in "$@"; do
  python3 -I "$D/assemble.py" "$P" "$W" "$L" > /dev/null
  python3 -I "$D/xref.py" "$W" "$L" --fix
  python3 -I "$D/assemble.py" "$P" "$W" "$L" --write-only
done
