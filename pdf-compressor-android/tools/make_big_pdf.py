#!/usr/bin/env python3
"""Writes a large test PDF (default ~500 MB) without holding it in memory.

Usage: make_big_pdf.py <output.pdf> [target-megabytes]

Pages alternate between large photographic JPEGs (with EXIF, standard Huffman tables),
large Flate-compressed raw images (no predictor, low compression level), and a few repeats
of earlier images stored as separate objects, like a merged scan.
"""
import io
import os
import random
import sys
import zlib

from PIL import Image, ImageDraw


def scan_image(seed, w, h):
    rnd = random.Random(seed)
    base = Image.linear_gradient("L").resize((w, h)).convert("RGB")
    noise = Image.merge("RGB", [Image.effect_noise((w, h), 40 + 10 * k) for k in range(3)])
    img = Image.blend(base, noise, 0.45)
    draw = ImageDraw.Draw(img)
    for _ in range(40):
        x, y = rnd.randint(0, w), rnd.randint(0, h)
        draw.rectangle([x, y, x + rnd.randint(20, 400), y + rnd.randint(10, 60)],
                       fill=(rnd.randint(0, 80),) * 3)
    return img


def chart_image(seed, w, h):
    rnd = random.Random(seed)
    img = Image.new("RGB", (w, h), (250, 250, 250))
    draw = ImageDraw.Draw(img)
    for _ in range(300):
        x, y = rnd.randint(0, w), rnd.randint(0, h)
        draw.rectangle([x, y, x + rnd.randint(5, 300), y + rnd.randint(5, 300)],
                       fill=(rnd.randint(0, 255), rnd.randint(0, 255), rnd.randint(0, 255)))
    return img


def main():
    path = sys.argv[1]
    target = int(sys.argv[2]) if len(sys.argv) > 2 else 500
    exif = Image.Exif()
    exif[0x010F] = "ScannerCo"
    exif[0x0131] = "ScanApp 2.1"
    exif_bytes = exif.tobytes()

    f = open(path, "wb")
    offsets = {}
    f.write(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")

    def write_obj(num, body):
        offsets[num] = f.tell()
        f.write(b"%d 0 obj\n" % num + body + b"\nendobj\n")

    def stream(dictionary, data):
        return ("<< %s /Length %d >>\nstream\n" % (dictionary, len(data))).encode() + data + b"\nendstream"

    num = 3  # 1 = catalog, 2 = pages
    kids = []
    image_objs = []
    page = 0
    while f.tell() < target * 1_000_000:
        kind = page % 5
        w, h = 2480, 1754
        if kind in (0, 1, 2):
            buf = io.BytesIO()
            scan_image(page, w, h).save(buf, "JPEG", quality=92, exif=exif_bytes)
            im = num
            write_obj(im, stream("/Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB "
                                 "/BitsPerComponent 8 /Filter /DCTDecode" % (w, h), buf.getvalue()))
            num += 1
        elif kind == 3:
            im = num
            raw = chart_image(page, w, h).tobytes()
            write_obj(im, stream("/Type /XObject /Subtype /Image /Width %d /Height %d /ColorSpace /DeviceRGB "
                                 "/BitsPerComponent 8 /Filter /FlateDecode" % (w, h), zlib.compress(raw, 1)))
            num += 1
        else:
            # Repeat an earlier image as a brand-new object (duplicate data).
            src = image_objs[len(image_objs) // 2]
            offsets_src = offsets[src]
            pos = f.tell()
            f.flush()
            with open(path, "rb") as r:
                r.seek(offsets_src)
                header = r.readline()
                body = bytearray()
                while True:
                    line = r.readline()
                    if line == b"endobj\n":
                        break
                    body += line
            f.seek(pos)
            im = num
            write_obj(im, bytes(body[:-1]))
            num += 1
        image_objs.append(im)
        content = num
        write_obj(content, stream("/Filter /FlateDecode", zlib.compress(
            b"q 595 0 0 421 0 210 cm /Im0 Do Q BT /F1 12 Tf 40 40 Td (Page %d) Tj ET" % (page + 1), 6)))
        num += 1
        pg = num
        write_obj(pg, ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /XObject << /Im0 %d 0 R >> "
                       "/Font << /F1 << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> >> >> /Contents %d 0 R >>"
                       % (im, content)).encode())
        num += 1
        kids.append(pg)
        page += 1
        if page % 10 == 0:
            print("%d pages, %d MB" % (page, f.tell() // 1_000_000), file=sys.stderr)
    write_obj(2, ("<< /Type /Pages /Kids [%s] /Count %d >>" % (" ".join("%d 0 R" % k for k in kids), len(kids))).encode())
    write_obj(1, b"<< /Type /Catalog /Pages 2 0 R >>")
    xref = f.tell()
    f.write(b"xref\n0 %d\n0000000000 65535 f \n" % num)
    for n in range(1, num):
        f.write(b"%010d 00000 n \n" % offsets[n])
    f.write(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (num, xref))
    f.close()
    print("wrote %s: %d pages, %.1f MB" % (path, len(kids), os.path.getsize(path) / 1e6))


if __name__ == "__main__":
    main()
