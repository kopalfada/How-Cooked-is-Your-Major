#!/usr/bin/env bash
# Checks that a compressed PDF is a lossless copy of the original:
#   1. qpdf finds no structural or stream-encoding errors,
#   2. both files have the same number of pages and the same extracted text,
#   3. every image decodes to exactly the same pixels (poppler's pdfimages),
#   4. every page renders to exactly the same pixels with two independent renderers
#      (poppler and MuPDF).
# Usage: verify-lossless.sh original.pdf compressed.pdf [dpi]
set -euo pipefail
orig=$1
comp=$2
dpi=${3:-60}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
fail() { echo "FAIL: $*"; exit 1; }

qpdf --check "$comp" >"$work/qpdf.txt" 2>&1 || { cat "$work/qpdf.txt"; fail "qpdf --check reported problems"; }

pages_o=$(pdfinfo "$orig" | awk '/^Pages:/{print $2}')
pages_c=$(pdfinfo "$comp" | awk '/^Pages:/{print $2}')
[ "$pages_o" = "$pages_c" ] || fail "page count $pages_o vs $pages_c"

pdftotext -q "$orig" "$work/o.txt"
pdftotext -q "$comp" "$work/c.txt"
cmp -s "$work/o.txt" "$work/c.txt" || fail "extracted text differs"

mkdir -p "$work/io" "$work/ic"
pdfimages -q -png "$orig" "$work/io/i" 2>/dev/null || true
pdfimages -q -png "$comp" "$work/ic/i" 2>/dev/null || true
(cd "$work/io" && sha256sum -- * 2>/dev/null) >"$work/io.sum" || true
(cd "$work/ic" && sha256sum -- * 2>/dev/null) >"$work/ic.sum" || true
cmp -s "$work/io.sum" "$work/ic.sum" || { diff "$work/io.sum" "$work/ic.sum" | head; fail "decoded images differ"; }
images=$(wc -l <"$work/io.sum")

mkdir -p "$work/po" "$work/pc" "$work/mo" "$work/mc"
pdftoppm -q -r "$dpi" "$orig" "$work/po/p"
pdftoppm -q -r "$dpi" "$comp" "$work/pc/p"
(cd "$work/po" && sha256sum -- *) >"$work/po.sum"
(cd "$work/pc" && sha256sum -- *) >"$work/pc.sum"
cmp -s "$work/po.sum" "$work/pc.sum" || fail "poppler renderings differ"

mutool draw -q -r "$dpi" -o "$work/mo/p%04d.pnm" "$orig" 2>/dev/null
mutool draw -q -r "$dpi" -o "$work/mc/p%04d.pnm" "$comp" 2>/dev/null
(cd "$work/mo" && sha256sum -- *) >"$work/mo.sum"
(cd "$work/mc" && sha256sum -- *) >"$work/mc.sum"
cmp -s "$work/mo.sum" "$work/mc.sum" || fail "MuPDF renderings differ"

echo "PASS: $pages_o pages, $images images identical; renderings identical (poppler + MuPDF)"
