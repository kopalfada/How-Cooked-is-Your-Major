#!/usr/bin/env python3
"""Builds PDFs that exercise every code path of the lossless compressor.

Usage: make_test_corpus.py <output-dir>

Needs Pillow, and cjpeg from libjpeg-turbo for the restart-marker, 4:2:2 and
arithmetic-coded JPEG variants.
"""
import base64
import io
import math
import os
import random
import subprocess
import sys
import zlib

from PIL import Image, ImageDraw


# --------------------------------------------------------------------------- encoders

def lzw_encode(data: bytes) -> bytes:
    """PDF LZWDecode encoder with EarlyChange = 1."""
    out, acc, nbits = bytearray(), 0, 0

    def emit(code, width):
        nonlocal acc, nbits
        acc = (acc << width) | code
        nbits += width
        while nbits >= 8:
            nbits -= 8
            out.append((acc >> nbits) & 0xFF)

    def width_for(next_code):
        return 12 if next_code >= 2048 else 11 if next_code >= 1024 else 10 if next_code >= 512 else 9

    table = {bytes([i]): i for i in range(256)}
    next_code = 258
    emit(256, 9)
    w = b""
    for b in data:
        wc = w + bytes([b])
        if wc in table:
            w = wc
            continue
        emit(table[w], width_for(next_code))
        table[wc] = next_code
        next_code += 1
        w = bytes([b])
        if next_code >= 4094:
            emit(256, width_for(next_code))
            table = {bytes([i]): i for i in range(256)}
            next_code = 258
    if w:
        emit(table[w], width_for(next_code))
        next_code += 1
    emit(257, width_for(next_code))
    if nbits:
        out.append((acc << (8 - nbits)) & 0xFF)
    return bytes(out)


def ascii85(data: bytes) -> bytes:
    return base64.a85encode(data, adobe=True)[2:]  # drop the "<~" prefix, keep "~>"


def ascii_hex(data: bytes) -> bytes:
    hexed = data.hex().upper()
    return ("\n".join(hexed[i:i + 64] for i in range(0, len(hexed), 64)) + ">").encode()


def run_length(data: bytes) -> bytes:
    out, i = bytearray(), 0
    while i < len(data):
        j = i
        while j < len(data) and j - i < 128 and data[j] == data[i]:
            j += 1
        if j - i >= 2:
            out += bytes([257 - (j - i), data[i]])
            i = j
            continue
        j = i
        while j < len(data) and j - i < 128 and not (j + 1 < len(data) and data[j] == data[j + 1]):
            j += 1
        j = max(j, i + 1)
        out += bytes([j - i - 1]) + data[i:j]
        i = j
    return bytes(out + b"\x80")


def png_predict(raw: bytes, row_bytes: int) -> bytes:
    """PNG 'Up' predictor rows (Predictor 12) for a /DecodeParms test."""
    out, prev = bytearray(), bytes(row_bytes)
    for r in range(0, len(raw), row_bytes):
        row = raw[r:r + row_bytes]
        out.append(2)
        out += bytes((row[i] - prev[i]) & 0xFF for i in range(row_bytes))
        prev = row
    return bytes(out)


# --------------------------------------------------------------------------- images

def photo(w, h, seed):
    rnd = random.Random(seed)
    img = Image.new("RGB", (w, h))
    px = img.load()
    cx, cy = rnd.uniform(0, w), rnd.uniform(0, h)
    for y in range(h):
        for x in range(w):
            d = math.hypot(x - cx, y - cy)
            px[x, y] = (
                int(128 + 100 * math.sin(d / 17.0 + seed)) & 0xFF,
                int(128 + 90 * math.cos(x / 23.0)) & 0xFF,
                (int(y * 255 / h) + rnd.randint(-12, 12)) & 0xFF,
            )
    draw = ImageDraw.Draw(img)
    for _ in range(12):
        x0, y0 = rnd.randint(0, w), rnd.randint(0, h)
        draw.ellipse([x0, y0, x0 + rnd.randint(10, 80), y0 + rnd.randint(10, 80)],
                     fill=(rnd.randint(0, 255), rnd.randint(0, 255), rnd.randint(0, 255)))
    draw.text((10, 10), "lossless %d" % seed, fill=(255, 255, 255))
    return img


def jpeg_pil(img, **kw):
    buf = io.BytesIO()
    img.save(buf, "JPEG", **kw)
    return buf.getvalue()


def jpeg_cjpeg(img, *args):
    ppm = io.BytesIO()
    img.save(ppm, "PPM")
    return subprocess.run(["cjpeg", *args], input=ppm.getvalue(), capture_output=True, check=True).stdout


def exif_blob():
    exif = Image.Exif()
    exif[0x010F] = "TestCam"         # Make
    exif[0x0110] = "Model 1"         # Model
    exif[0x0131] = "compressor-test"  # Software
    return exif.tobytes()


# --------------------------------------------------------------------------- PDF writer

class PdfWriter:
    def __init__(self):
        self.objects = {}  # (num, gen) -> bytes
        self.next = 1

    def reserve(self):
        n = self.next
        self.next += 1
        return n

    def put(self, num, body, gen=0):
        self.objects[(num, gen)] = body if isinstance(body, bytes) else body.encode("latin-1")
        return num

    def add(self, body, gen=0):
        return self.put(self.reserve(), body, gen)

    @staticmethod
    def stream(dictionary, data, length_ref=None):
        length = ("%d 0 R" % length_ref) if length_ref else str(len(data))
        return ("<< %s /Length %s >>\nstream\n" % (dictionary, length)).encode("latin-1") + data + b"\nendstream"

    def add_stream(self, dictionary, data):
        return self.add(self.stream(dictionary, data))

    def write(self, path, root, info=None, revisions=()):
        out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
        offsets = {}
        for (num, gen), body in sorted(self.objects.items()):
            offsets[(num, gen)] = len(out)
            out += b"%d %d obj\n" % (num, gen) + body + b"\nendobj\n"
        size = max(n for n, _ in self.objects) + 1
        xref = len(out)
        out += b"xref\n0 %d\n0000000000 65535 f \n" % size
        for n in range(1, size):
            key = next((k for k in offsets if k[0] == n), None)
            if key:
                out += b"%010d %05d n \n" % (offsets[key], key[1])
            else:
                out += b"0000000000 00001 f \n"
        trailer = "<< /Size %d /Root %d 0 R%s /ID [<0123456789ABCDEF0123456789ABCDEF><0123456789ABCDEF0123456789ABCDEF>] >>" % (
            size, root, (" /Info %d 0 R" % info) if info else "")
        out += b"trailer\n" + trailer.encode() + b"\nstartxref\n%d\n%%%%EOF\n" % xref
        # Incremental updates: each revision is a dict {num: body}.
        prev = xref
        for revision in revisions:
            rev_offsets = {}
            for num, body in sorted(revision.items()):
                rev_offsets[num] = len(out)
                out += b"%d 0 obj\n" % num + body + b"\nendobj\n"
            xref = len(out)
            size = max(size, max(rev_offsets) + 1)
            out += b"xref\n"
            for num in sorted(rev_offsets):
                out += b"%d 1\n%010d 00000 n \n" % (num, rev_offsets[num])
            out += ("trailer\n<< /Size %d /Root %d 0 R /Prev %d >>\nstartxref\n%d\n%%%%EOF\n" % (
                size, root, prev, xref)).encode()
            prev = xref
        with open(path, "wb") as f:
            f.write(out)


# --------------------------------------------------------------------------- documents

FONT_PATH = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"


def build_stress(path):
    """Many filters and image types, duplicates, thumbnails, PieceInfo, incremental update."""
    pdf = PdfWriter()
    pages_ref = pdf.reserve()
    helv = pdf.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")

    # Embedded TrueType font, embedded twice as separate objects (duplicate font files).
    ttf = open(FONT_PATH, "rb").read()
    widths = " ".join(str(500 + (i % 7) * 20) for i in range(32, 127))
    fonts = []
    for _ in range(2):
        file_ref = pdf.add_stream("/Length1 %d /Filter /FlateDecode" % len(ttf), zlib.compress(ttf, 3))
        desc = pdf.add("<< /Type /FontDescriptor /FontName /DejaVuSans /Flags 32 /FontBBox [-1021 -463 1793 1232] "
                       "/ItalicAngle 0 /Ascent 928 /Descent -236 /CapHeight 700 /StemV 80 /FontFile2 %d 0 R >>" % file_ref)
        w_ref = pdf.add("[%s]" % widths)
        fonts.append(pdf.add("<< /Type /Font /Subtype /TrueType /BaseFont /DejaVuSans /FirstChar 32 /LastChar 126 "
                             "/Widths %d 0 R /FontDescriptor %d 0 R /Encoding /WinAnsiEncoding >>" % (w_ref, desc)))

    images = {}
    base = photo(320, 240, 1)
    gray = base.convert("L")
    exif = exif_blob()
    jpegs = {
        "baseline": jpeg_pil(base, quality=88),
        "exif_comment": jpeg_pil(base, quality=80, exif=exif, comment=b"made by a test"),
        "gray": jpeg_pil(gray, quality=85),
        "s444": jpeg_pil(photo(200, 150, 2), quality=90, subsampling=0),
        "progressive": jpeg_pil(photo(240, 180, 3), quality=85, progressive=True, exif=exif),
        "restart": jpeg_cjpeg(photo(257, 191, 4), "-quality", "82", "-restart", "3"),
        "restart_rows": jpeg_cjpeg(photo(130, 77, 5), "-quality", "75", "-restart", "1B", "-sample", "2x1"),
        "optimized": jpeg_cjpeg(photo(160, 120, 6), "-quality", "85", "-optimize"),
        "arithmetic": jpeg_cjpeg(photo(160, 120, 7), "-quality", "85", "-arithmetic"),
        "odd_size": jpeg_pil(photo(33, 17, 8), quality=70),
    }
    cmyk = jpeg_pil(photo(180, 120, 9).convert("CMYK"), quality=85)
    for name, data in jpegs.items():
        im = Image.open(io.BytesIO(data))
        cs = "/DeviceGray" if im.mode == "L" else "/DeviceRGB"
        images[name] = pdf.add_stream("/Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace %s "
                                      "/BitsPerComponent 8 /Filter /DCTDecode" % (im.width, im.height, cs), data)
    images["cmyk"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 180 /Height 120 /ColorSpace /DeviceCMYK "
                                    "/BitsPerComponent 8 /Decode [1 0 1 0 1 0 1 0] /Filter /DCTDecode", cmyk)
    # The same JPEG again as a separate object (duplicate).
    images["baseline_dup"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 320 /Height 240 /ColorSpace /DeviceRGB "
                                            "/BitsPerComponent 8 /Filter /DCTDecode", jpegs["baseline"])
    # Filter chains around JPEG data.
    images["a85_dct"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 320 /Height 240 /ColorSpace /DeviceRGB "
                                       "/BitsPerComponent 8 /Filter [/ASCII85Decode /DCTDecode]", ascii85(jpegs["exif_comment"]))
    images["flate_dct"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 320 /Height 240 /ColorSpace /DeviceRGB "
                                         "/BitsPerComponent 8 /Filter [/FlateDecode /DCTDecode]", zlib.compress(jpegs["baseline"], 1))

    # Raw images: uncompressed RGB, Flate without predictor, Flate with PNG Up predictor,
    # 16-bit gray, 1-bit mask, indexed, LZW, RunLength, ASCIIHex.
    smooth = Image.linear_gradient("L").resize((300, 200)).convert("RGB")
    smooth_raw = smooth.tobytes()
    images["raw_rgb"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 300 /Height 200 /ColorSpace /DeviceRGB "
                                       "/BitsPerComponent 8", smooth_raw)
    shot = photo(256, 160, 10).quantize(16).convert("RGB")
    images["flate_rgb"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 256 /Height 160 /ColorSpace /DeviceRGB "
                                         "/BitsPerComponent 8 /Filter /FlateDecode", zlib.compress(shot.tobytes(), 6))
    images["flate_pred"] = pdf.add_stream(
        "/Type /XObject /Subtype /Image /Width 256 /Height 160 /ColorSpace /DeviceRGB /BitsPerComponent 8 "
        "/Filter /FlateDecode /DecodeParms << /Predictor 12 /Colors 3 /BitsPerComponent 8 /Columns 256 >>",
        zlib.compress(png_predict(shot.tobytes(), 256 * 3), 4))
    g16 = b"".join(((x * 257 + y * 31) & 0xFFFF).to_bytes(2, "big") for y in range(64) for x in range(100))
    images["gray16"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 100 /Height 64 /ColorSpace /DeviceGray "
                                      "/BitsPerComponent 16 /Filter /FlateDecode", zlib.compress(g16, 1))
    mask = Image.new("1", (90, 90), 0)
    ImageDraw.Draw(mask).ellipse([5, 5, 85, 85], fill=1)
    images["mask"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 90 /Height 90 /ImageMask true "
                                    "/BitsPerComponent 1 /Decode [1 0]", mask.tobytes())
    pal = photo(120, 90, 11).quantize(64)
    palette = bytes(pal.getpalette()[:64 * 3])
    images["indexed"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 120 /Height 90 /ColorSpace "
                                       "[/Indexed /DeviceRGB 63 <%s>] /BitsPerComponent 8 /Filter /LZWDecode" % palette.hex(),
                                       lzw_encode(pal.tobytes()))
    images["rle"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 300 /Height 200 /ColorSpace /DeviceRGB "
                                   "/BitsPerComponent 8 /Filter /RunLengthDecode", run_length(smooth_raw))
    images["hex"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 64 /Height 48 /ColorSpace /DeviceGray "
                                   "/BitsPerComponent 8 /Filter /ASCIIHexDecode", ascii_hex(gray.resize((64, 48)).tobytes()))
    from PIL import ImageCms
    srgb = ImageCms.ImageCmsProfile(ImageCms.createProfile("sRGB")).tobytes()
    # Two identical ICC profile streams (duplicates), the second one uncompressed.
    icc = pdf.add_stream("/N 3 /Alternate /DeviceRGB", srgb)
    icc_dup = pdf.add_stream("/N 3 /Alternate /DeviceRGB", srgb)
    images["icc"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 300 /Height 200 /ColorSpace [/ICCBased %d 0 R] "
                                   "/BitsPerComponent 8 /Filter /FlateDecode" % icc, zlib.compress(smooth_raw, 9))
    images["icc_dup"] = pdf.add_stream("/Type /XObject /Subtype /Image /Width 256 /Height 160 /ColorSpace [/ICCBased %d 0 R] "
                                       "/BitsPerComponent 8" % icc_dup, shot.tobytes())

    form = pdf.add_stream("/Type /XObject /Subtype /Form /BBox [0 0 100 100] /Resources << /Font << /F1 %d 0 R >> >>" % helv,
                          b"0 0 1 rg 0 0 100 100 re f BT /F1 12 Tf 1 1 1 rg 10 45 Td (form xobject) Tj ET")
    gs = pdf.add("<< /Type /ExtGState /CA 0.5 /ca 0.5 >>")
    gs_dup = pdf.add("<< /Type /ExtGState /CA 0.5 /ca 0.5 >>")

    names = list(images)
    pages = []
    per_page = 6
    for p in range(0, len(names), per_page):
        chunk = names[p:p + per_page]
        xobjects = " ".join("/Im%d %d 0 R" % (i, images[n]) for i, n in enumerate(chunk))
        ops = ["BT /F1 14 Tf 40 800 Td (Page %d: %s) Tj ET" % (p // per_page + 1, ", ".join(chunk))]
        ops.append("BT /F2 11 Tf 40 780 Td (Embedded TrueType text, %d) Tj ET" % p)
        for i, n in enumerate(chunk):
            x, y = 40 + (i % 2) * 270, 520 - (i // 2) * 240
            ops.append("q 250 0 0 180 %d %d cm /Im%d Do Q" % (x, y, i))
        ops.append("q /GS1 gs 1 0 0 rg 400 60 150 40 re f Q q 1 0 0 1 40 40 cm /Fm1 Do Q")
        content = "\n".join(ops).encode()
        if p == 0:
            contents = pdf.add_stream("", content)  # uncompressed content stream
        elif p == per_page:
            contents = pdf.add_stream("/Filter /LZWDecode", lzw_encode(content))
        elif p == 2 * per_page:
            contents = pdf.add_stream("/Filter [/ASCII85Decode /FlateDecode]", ascii85(zlib.compress(content, 1)))
        else:
            contents = pdf.add_stream("/Filter /FlateDecode", zlib.compress(content, 1))
        font2 = fonts[(p // per_page) % 2]
        resources = ("<< /Font << /F1 %d 0 R /F2 %d 0 R >> /XObject << %s /Fm1 %d 0 R >> /ExtGState << /GS1 %d 0 R >> >>"
                     % (helv, font2, xobjects, form, gs if p == 0 else gs_dup))
        extra = ""
        if p == 0:
            thumb = pdf.add_stream("/Width 30 /Height 40 /ColorSpace /DeviceRGB /BitsPerComponent 8",
                                   smooth.resize((30, 40)).tobytes())
            extra += " /Thumb %d 0 R" % thumb
        if p == per_page:
            private = pdf.add_stream("", os.urandom(4000))
            extra += " /PieceInfo << /Illustrator << /Private << /AIPrivateData1 %d 0 R >> /LastModified (D:20240101) >> >>" % private
            extra += " /LastModified (D:20240101)"
        pages.append(pdf.add("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 595 842] /Resources %s /Contents %d 0 R%s >>"
                             % (pages_ref, resources, contents, extra)))
    # A page whose content stream uses an indirect /Length and a generation-1 object.
    length_obj = pdf.reserve()
    content = b"BT /F1 20 Tf 100 700 Td (Indirect length and generation 1) Tj ET 0 0 1 RG 5 w 100 100 m 400 400 l S"
    gen1 = pdf.reserve()
    pdf.put(gen1, PdfWriter.stream("", content, length_ref=length_obj), gen=1)
    pdf.put(length_obj, str(len(content)))
    pages.append(pdf.add("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 %d 0 R >> >> "
                         "/Contents %d 1 R >>" % (pages_ref, helv, gen1)))
    pdf.put(pages_ref, "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % p for p in pages), len(pages)))
    catalog = pdf.add("<< /Type /Catalog /Pages %d 0 R >>" % pages_ref)
    info = pdf.add("<< /Title (Compressor stress test) /Producer (make_test_corpus.py) >>")
    pdf.add_stream("", b"orphan object that nothing references" * 100)

    # Incremental update: replace the first page's content.
    first_page_contents = PdfWriter.stream("/Filter /FlateDecode", zlib.compress(
        b"BT /F1 24 Tf 40 800 Td (Revised in an incremental update) Tj ET q 250 0 0 180 40 520 cm /Im0 Do Q", 9))
    new_contents_num = pdf.next + 10
    page0 = pdf.objects[(pages[0], 0)].decode("latin-1")
    page0 = page0.rsplit("/Contents", 1)[0] + "/Contents %d 0 R /Thumb %s >>" % (
        new_contents_num, page0.split("/Thumb ")[1].split(">>")[0].strip())
    pdf.write(path, catalog, info, revisions=[{new_contents_num: first_page_contents, pages[0]: page0.encode("latin-1")}])


def build_scan_like(path, pages=6, size=(1240, 1754)):
    """Big photographic JPEG pages, like a scanned document."""
    pdf = PdfWriter()
    pages_ref = pdf.reserve()
    kids = []
    for i in range(pages):
        img = photo(size[0] // 4, size[1] // 4, 100 + i).resize(size, Image.BICUBIC)
        data = jpeg_pil(img, quality=90, exif=exif_blob())
        im = pdf.add_stream("/Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB "
                            "/BitsPerComponent 8 /Filter /DCTDecode" % size, data)
        content = pdf.add_stream("/Filter /FlateDecode", zlib.compress(b"q 595 0 0 842 0 0 cm /Im0 Do Q", 6))
        kids.append(pdf.add("<< /Type /Page /Parent %d 0 R /MediaBox [0 0 595 842] /Resources << /XObject << /Im0 %d 0 R >> >> "
                            "/Contents %d 0 R >>" % (pages_ref, im, content)))
    pdf.put(pages_ref, "<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % k for k in kids), len(kids)))
    catalog = pdf.add("<< /Type /Catalog /Pages %d 0 R >>" % pages_ref)
    pdf.write(path, catalog)


def main():
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    build_stress(os.path.join(out, "stress.pdf"))
    build_scan_like(os.path.join(out, "scan_like.pdf"))
    print("corpus written to", out)


if __name__ == "__main__":
    main()
