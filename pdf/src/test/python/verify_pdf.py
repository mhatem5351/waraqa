"""Checks PDFs written by PdfWriter against real engines. Called from PdfWriterToolsTest; exits non-zero on failure."""
import io
import json
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import unicodedata
from pathlib import Path

import pymupdf as fitz  # MuPDF
import numpy as np
import pypdf
import pypdfium2
from PIL import Image

PAGE_W, PAGE_H = 595.0, 842.0
PT = 2.0  # Position tolerance in points.

# Text, then box normalised to the page with a top-left origin. Mirrors PdfFixtures.sampleOcr.
SAMPLE = [
    ("Invoice", 0.10, 0.10, 0.25, 0.13), ("number", 0.27, 0.10, 0.42, 0.13), ("12345", 0.44, 0.10, 0.56, 0.13),
    ("الفاتورة", 0.75, 0.20, 0.90, 0.23), ("الضريبية", 0.57, 0.20, 0.73, 0.23), ("مدفوعة", 0.43, 0.20, 0.55, 0.23),
    ("نموذج", 0.78, 0.30, 0.90, 0.33), ("PDF", 0.68, 0.30, 0.76, 0.33), ("الجديد", 0.53, 0.30, 0.66, 0.33),
    ("2026", 0.42, 0.30, 0.51, 0.33),
]

failures = []


def expect(condition, message):
    print(("ok   " if condition else "FAIL ") + message)
    if not condition:
        failures.append(message)


def boxes_match(found, expected_box, label):
    x0, y0, x1, y1 = found
    ex0, ey0, ex1, ey1 = (expected_box[0] * PAGE_W, expected_box[1] * PAGE_H,
                          expected_box[2] * PAGE_W, expected_box[3] * PAGE_H)
    good = abs(x0 - ex0) < PT and abs(x1 - ex1) < PT and abs(y0 - ey0) < PT and abs(y1 - ey1) < PT
    expect(good, f"{label}: box ({x0:.1f},{y0:.1f},{x1:.1f},{y1:.1f}) vs ({ex0:.1f},{ey0:.1f},{ex1:.1f},{ey1:.1f})")


def check_structure(path):
    reader = pypdf.PdfReader(path)
    expect(len(reader.pages) == 3, "pypdf reads three pages")
    expect(reader.metadata.title == "فاتورة (Invoice) \\ test", f"title round-trips: {reader.metadata.title!r}")
    expect(str(reader.metadata.get("/CreationDate", "")).startswith("D:2026"), "creation date is present")
    doc = fitz.open(path)
    expect(doc.page_count == 3 and not doc.is_repaired, "MuPDF opens it without repair")
    filters = [doc.xref_get_key(x, "Filter")[1] for x in range(1, doc.xref_length()) if doc.xref_get_key(x, "Subtype")[1] == "/Image"]
    expect(filters == ["/DCTDecode", "/DCTDecode", "/CCITTFaxDecode"], f"image filters {filters}")
    expect(doc[1].get_images()[0][5] == "DeviceGray", "grey JPEG uses DeviceGray")
    expect(doc[0].get_images()[0][5] == "DeviceRGB", "colour JPEG uses DeviceRGB")


def tiff_g4(data, width, height):
    """Wraps raw G4 data in a minimal TIFF, so libtiff decodes the stream without any PDF machinery."""
    entries = [(256, 4, width), (257, 4, height), (258, 3, 1), (259, 3, 4), (262, 3, 0),
               (273, 4, 8 + 2 + 12 * 8 + 4), (278, 4, height), (279, 4, len(data))]
    ifd = struct.pack("<H", len(entries))
    for tag, kind, value in entries:
        ifd += struct.pack("<HHI", tag, kind, 1) + (struct.pack("<I", value) if kind == 4 else struct.pack("<HH", value, 0))
    return struct.pack("<2sHI", b"II", 42, 8) + ifd + struct.pack("<I", 0) + data


def check_g4(directory):
    have_poppler = shutil.which("pdfimages") is not None
    for size_file in sorted(Path(directory).glob("*.size")):
        name = size_file.stem
        width, height = map(int, size_file.read_text().split())
        raw = np.frombuffer((size_file.with_suffix(".bits")).read_bytes(), dtype=np.uint8)
        expected_black = np.unpackbits(raw).reshape(height, -1)[:, :width].astype(bool)
        pdf = size_file.with_suffix(".pdf")

        # MuPDF: decode the image object itself. Output sample 0 is black.
        doc = fitz.open(pdf)
        xref = doc[0].get_images()[0][0]
        pix = fitz.Pixmap(doc, xref)
        mupdf = np.frombuffer(pix.samples, dtype=np.uint8).reshape(pix.height, pix.stride)[:, :pix.width] if pix.n == 1 else None
        same = pix.n == 1 and pix.width == width and pix.height == height and np.array_equal(mupdf < 128, expected_black)
        expect(same, f"{name}: MuPDF decodes the image identically")

        # MuPDF rendering at one pixel per point goes through the page, not just the image.
        render = doc[0].get_pixmap(dpi=72, colorspace=fitz.csGRAY, alpha=False)
        pixels = np.frombuffer(render.samples, dtype=np.uint8).reshape(render.height, render.stride)[:, :render.width]
        expect(pixels.shape == (height, width) and np.array_equal(pixels < 128, expected_black), f"{name}: MuPDF page render is identical")

        # libtiff through Pillow, fed the raw stream.
        data = pypdf.PdfReader(pdf).pages[0]["/Resources"]["/XObject"]["/Im0"].get_object()._data
        tiff = Image.open(io.BytesIO(tiff_g4(data, width, height)))
        tiff.load()
        decoded = np.array(tiff.convert("L")) < 128
        expect(np.array_equal(decoded, expected_black), f"{name}: libtiff decodes the stream identically")

        # PDFium, the engine in Chrome and Android.
        pdfium = pypdfium2.PdfDocument(str(pdf))
        bitmap = pdfium[0].render(scale=1, grayscale=True).to_numpy()
        pdfium.close()
        if bitmap.ndim == 3:
            bitmap = bitmap[:, :, 0]
        expect(bitmap.shape == (height, width) and np.array_equal(bitmap < 128, expected_black), f"{name}: PDFium render is identical")

        if have_poppler:
            # pdfimages runs poppler's own decoder. pdftoppm is not comparable: Splash resamples 1-bit images.
            with tempfile.TemporaryDirectory() as tmp:
                subprocess.run(["pdfimages", "-png", str(pdf), f"{tmp}/p"], check=True)
                poppler = np.array(Image.open(f"{tmp}/p-000.png").convert("L")) < 128
            expect(np.array_equal(poppler, expected_black), f"{name}: poppler decodes the image identically")


def check_words(words, label, visual=False):
    """words: list of (x0, y0, x1, y1, text), in points with a top-left origin. Poppler's -bbox reports visual order."""
    for text, *box in SAMPLE:
        wanted = text[::-1] if visual and any("\u0600" <= c <= "\u06ff" for c in text) else text
        found = [w for w in words if unicodedata.normalize("NFC", w[4]) == wanted]
        expect(len(found) >= 1, f"{label}: finds {text} ({[w[4] for w in words][:14] if not found else ''})")
        if found:
            boxes_match(found[0][:4], box, f"{label}: {text}")


def check_text(path):
    doc = fitz.open(path)
    page = doc[0]
    check_words([w[:5] for w in page.get_text("words")], "MuPDF words")
    for word, _, _, _, _ in [(s[0], 0, 0, 0, 0) for s in SAMPLE]:
        expect(len(page.search_for(word)) >= 1, f"MuPDF search finds {word}")
    hits = page.search_for("الضريبية")
    if hits:
        # MuPDF reports one rectangle per RTL character.
        union = fitz.Rect(hits[0])
        for hit in hits[1:]:
            union |= hit
        boxes_match(tuple(union), (0.57, 0.20, 0.73, 0.23), "MuPDF search box")

    # Poppler: word boxes from -bbox and reading text from plain mode.
    if shutil.which("pdftotext"):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["pdftotext", "-bbox", str(path), f"{tmp}/o.html"], check=True)
            html = Path(tmp, "o.html").read_text(encoding="utf-8")
            subprocess.run(["pdftotext", "-layout", str(path), f"{tmp}/o.txt"], check=True)
            plain = Path(tmp, "o.txt").read_text(encoding="utf-8")
        words = [(float(a), float(b), float(c), float(d), t) for a, b, c, d, t in re.findall(
            r'<word xMin="([\d.]+)" yMin="([\d.]+)" xMax="([\d.]+)" yMax="([\d.]+)">(.*?)</word>', html)]
        check_words(words, "poppler bbox", visual=True)
        print("poppler -layout:\n" + plain)
        for line in ("Invoice number 12345", "الفاتورة الضريبية مدفوعة"):
            expect(line in re.sub(r" +", " ", plain), f"poppler plain text holds {line}")
        mixed = re.sub(r" +", " ", next(l for l in plain.splitlines() if "PDF" in l)).strip()
        expect(all(w in mixed for w in ("نموذج", "PDF", "الجديد", "2026")), f"poppler mixed line holds every word: {mixed}")

    # PDFium: the text as the page holds it, and search.
    pdfium = pypdfium2.PdfDocument(str(path))
    text_page = pdfium[0].get_textpage()
    all_text = text_page.get_text_bounded()
    print("PDFium text:\n" + all_text)
    for text, *_ in SAMPLE:
        expect(text in all_text, f"PDFium text holds {text}")
        searcher = text_page.search(text)
        expect(searcher.get_next() is not None, f"PDFium search finds {text}")
    pdfium.close()

    extracted = pypdf.PdfReader(path).pages[0].extract_text()
    print("pypdf text:\n" + extracted)
    for text, *_ in SAMPLE:
        expect(text in extracted, f"pypdf text holds {text}")


def check_invisible(plain, with_text):
    def render_all(path):
        doc = fitz.open(path)
        mupdf = np.frombuffer(doc[0].get_pixmap(dpi=100, alpha=False).samples, dtype=np.uint8)
        pdfium = pypdfium2.PdfDocument(str(path))
        other = pdfium[0].render(scale=100 / 72).to_numpy().copy()
        pdfium.close()
        return mupdf, other

    a, b = render_all(plain), render_all(with_text)
    expect(np.array_equal(a[0], b[0]), "MuPDF: text layer changes no pixel")
    expect(np.array_equal(a[1], b[1]), "PDFium: text layer changes no pixel")
    if shutil.which("pdftoppm"):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["pdftoppm", "-r", "100", "-singlefile", str(plain), f"{tmp}/a"], check=True)
            subprocess.run(["pdftoppm", "-r", "100", "-singlefile", str(with_text), f"{tmp}/b"], check=True)
            expect(np.array_equal(np.array(Image.open(f"{tmp}/a.ppm")), np.array(Image.open(f"{tmp}/b.ppm"))), "poppler: text layer changes no pixel")


def check_unicode(path):
    doc = fitz.open(path)
    text = unicodedata.normalize("NFC", doc[0].get_text())
    print("MuPDF text:\n" + text)
    for expected in ("𝐀BC", "😀end", "café", "نص"):
        expect(expected in text, f"MuPDF text holds {expected}")
    # MuPDF breaks a word with tashkeel into pieces, as it does for any PDF with full-width marks, but loses nothing.
    pieces = "".join(text.split()).replace("\u0651", "")
    expect(all(c in pieces for c in "محد\u064e\u064f"), "MuPDF keeps letters and tashkeel")
    expect("degenerate" not in text, "degenerate box is skipped")
    expect("‏" not in text and "\ud83d" not in repr(text.encode("utf-8", "replace")), "bidi marks and lone surrogates are gone")
    expect(len(doc[0].search_for("𝐀BC")) >= 1, "MuPDF search finds a supplementary character")

    if shutil.which("pdftotext"):
        plain = subprocess.run(["pdftotext", str(path), "-"], capture_output=True, check=True).stdout.decode("utf-8")
        print("poppler text:\n" + plain)
        for expected in ("𝐀BC", "😀end", "café", "نص", unicodedata.normalize("NFC", "مُحَمَّد")):
            expect(expected in unicodedata.normalize("NFC", plain), f"poppler text holds {expected}")

    pdfium = pypdfium2.PdfDocument(str(path))
    text = pdfium[0].get_textpage().get_text_bounded()
    print("PDFium text:\n" + text)
    for expected in ("𝐀BC", "😀end", "café", "نص", unicodedata.normalize("NFC", "مُحَمَّد")):
        expect(expected in unicodedata.normalize("NFC", text), f"PDFium text holds {expected}")
    pdfium.close()


def check_tricky(path):
    # Engines disagree on how to order neutrals and digits inside one word, so check the runs, not the exact string.
    terms = ("نص", "رقم", "123", "PDF", "عربي", "كتاب،")
    doc = fitz.open(path)
    text = doc[0].get_text()
    print("MuPDF text:\n" + text)
    for term in terms:
        expect(term in text, f"MuPDF text holds {term}")
    if shutil.which("pdftotext"):
        plain = subprocess.run(["pdftotext", str(path), "-"], capture_output=True, check=True).stdout.decode("utf-8")
        plain = re.sub("[\u202a-\u202e]", "", plain)
        print("poppler text:\n" + plain)
        for term in terms + ("١٢٣٤",):
            expect(term in plain, f"poppler text holds {term}")
    pdfium = pypdfium2.PdfDocument(str(path))
    text = pdfium[0].get_textpage().get_text_bounded()
    print("PDFium text:\n" + text)
    # Arabic-Indic digits run left to right. MuPDF alone reverses them, so it isn't asked.
    for term in terms + ("١٢٣٤",):
        expect(term in text, f"PDFium text holds {term}")
    pdfium.close()


if __name__ == "__main__":
    check, *args = sys.argv[1:]
    {"structure": check_structure, "g4": check_g4, "text": check_text, "invisible": check_invisible, "tricky": check_tricky, "unicode": check_unicode}[check](*args)
    if failures:
        print(f"\n{len(failures)} failures")
        for failure in failures[:40]:
            print("  " + failure)
        sys.exit(1)
