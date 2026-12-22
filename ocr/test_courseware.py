"""Run from repository root with Python 3.12 and ocr/requirements-test.txt."""
import io
import os
import secrets
import unittest
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED

import xlwt
from PIL import Image, ImageDraw, ImageOps
from reportlab.pdfgen.canvas import Canvas

os.environ["OCR_TOKEN"] = secrets.token_hex(32)
os.environ.pop("OCR_LOCAL_VISION_MODEL", None)
from service import courseware_ocr
from courseware import extract
from courseware_formats import DOCS, IMAGES

LESSON = Path(__file__).resolve().parents[1] / "scripts/fixtures/lesson.png"


def packed(entries):
    stream = io.BytesIO()
    with ZipFile(stream, "w", ZIP_DEFLATED) as archive:
        for key, value in entries.items():
            archive.writestr(key, value)
    return stream.getvalue()


def document(ext):
    doc = ext == "docx"
    base = "word/" if doc else "ppt/slides/"
    name = "document.xml" if doc else "slide2.xml"
    return packed({base + name: '<root xmlns:r="rel"><p><t>Lesson</t></p><blip r:embed="r1"/></root>',
                   base + "_rels/" + name + ".rels":
                       '<Relationships><Relationship Id="r1" Type="rel/image" Target="' +
                       ("" if doc else "../") + 'media/file.png"/></Relationships>',
                   ("word" if doc else "ppt") + "/media/file.png": LESSON.read_bytes()})


def bitmap(image, ext="png"):
    stream = io.BytesIO()
    image.save(stream, format="JPEG" if ext == "jpg" else ext.upper())
    return stream.getvalue()


def pdf_sample():
    stream = io.BytesIO()
    pdf = Canvas(stream, pagesize=(500, 300))
    for title, picture in [(True, False), (False, True), (True, True)]:
        if title:
            pdf.drawString(40, 250, "Lesson")
        if picture:
            pdf.drawImage(str(LESSON), 15, 80, 440, 80)
        pdf.showPage()
    pdf.save()
    return stream.getvalue()


def read(ext, data, mode="AUTO", offset=0):
    return extract(ext, data, mode, offset, courseware_ocr)


def strokes():
    page = Image.new("RGB", (420, 145), "#fffef0")
    pen = ImageDraw.Draw(page)
    for points in [
        [(40,35),(37,110)], [(86,34),(84,110)], [(38,73),(84,70)],
        [(166,36),(116,35),(114,109),(167,107)], [(115,73),(157,71)],
        [(194,33),(192,108),(238,106)], [(259,33),(257,108),(301,106)],
        [(346,33),(325,39),(316,59),(316,91),(330,108),(355,108),(370,93),
         (372,61),(364,40),(345,32)]]:
        pen.line(points, fill="#172344", width=7, joint="curve")
    return page


class Readers(unittest.TestCase):
    def test_documents(self):
        book = xlwt.Workbook()
        book.add_sheet("Sheet").write(0, 0, "Lesson")
        stream = io.BytesIO()
        book.save(stream)
        examples = dict.fromkeys(["txt", "md", "markdown", "text"], b"Lesson")
        examples.update(csv=b"Lesson,notes", json=b'{"title":"Lesson"}', xml=b"<p>Lesson</p>",
                        html=b"<script>hidden</script><p>Lesson</p>", htm=b"<p>Lesson</p>",
                        zip=packed({"unit/notes.txt": "Lesson"}), xls=stream.getvalue(),
                        xlsx=packed({"xl/sharedStrings.xml": "<sst><si><t>Lesson</t></si></sst>",
                                     "xl/worksheets/sheet1.xml": '<sheet><row><c t="s"><v>0</v></c></row></sheet>'}),
                        epub=packed({"META-INF/container.xml": '<container><rootfile full-path="book.opf"/></container>',
                                     "book.opf": '<package><item id="u" href="u.xhtml"/><itemref idref="u"/></package>',
                                     "u.xhtml": "<p>Lesson</p>"}))
        self.assertEqual(DOCS, set(examples) | {"pdf", "docx", "pptx"})
        for ext, data in examples.items():
            with self.subTest(ext=ext):
                value = read(ext, data)["blocks"][0]["text"]
                self.assertIn("Lesson", value)
                self.assertNotIn("hidden", value)

    def test_office(self):
        for ext in ["docx", "pptx"]:
            with self.subTest(ext=ext):
                first, image = read(ext, document(ext))["blocks"]
                self.assertEqual("Lesson", first["text"])
                self.assertIn("Computer", image["text"])

    def test_pdf(self):
        blocks = read("pdf", pdf_sample())["blocks"]
        self.assertEqual(["TEXT", "OCR", "TEXT", "OCR"], [b["kind"] for b in blocks])
        for i in [1, 3]:
            self.assertIn("Computer", blocks[i]["text"])

    def test_long_pdf_and_error_codes(self):
        def pages(count, password=None):
            stream = io.BytesIO()
            doc = Canvas(stream, encrypt=password)
            for i in range(count):
                doc.drawString(50, 600, f"Lesson {i}")
                doc.showPage()
            doc.save()
            return stream.getvalue()

        data = pages(161)
        first = read("pdf", data)
        self.assertEqual(first["nextOffset"], 160)
        last = read("pdf", data, offset=160)
        self.assertIsNone(last["nextOffset"])
        self.assertEqual([b["text"] for b in first["blocks"] + last["blocks"]],
                         [f"Lesson {i}" for i in range(161)])
        with self.assertRaisesRegex(ValueError, "PDF_PAGE_LIMIT"):
            read("pdf", pages(501))
        with self.assertRaisesRegex(ValueError, "FILE_ENCRYPTED"):
            read("pdf", pages(1, "secret"))
        with self.assertRaisesRegex(ValueError, "CONTENT_EMPTY"):
            read("txt", b"   ")

    def test_images(self):
        with Image.open(LESSON) as page:
            for ext in sorted(IMAGES):
                with self.subTest(ext=ext):
                    self.assertIn("Computer", read(ext, bitmap(page, ext))["blocks"][0]["text"])

    def test_strokes(self):
        for mode, image in [("HANDWRITING", strokes()), ("BOARD", ImageOps.invert(strokes()))]:
            with self.subTest(mode=mode):
                block = read("png", bitmap(image), mode)["blocks"][0]
                self.assertTrue(block["reviewLines"])
                self.assertIn("HELLO", block["text"].upper().replace(" ", ""))

    def test_invalid(self):
        for ext, data in [("pdf", b"no"), ("png", b"no"), ("txt", b"\xff"),
                          ("xml", b'<!DOCTYPE data><root/>'),
                          ("zip", packed({"../unsafe.txt":"bad"})),
                          ("zip", packed({"large.txt": bytes(13*1024*1024)}))]:
            with self.subTest(ext=ext), self.assertRaises(ValueError):
                read(ext, data)

    def test_partial(self):
        value = read("zip", packed({"image.png": b"broken", "ok.txt": "Lesson"}))
        self.assertEqual("Lesson", value["blocks"][0]["text"])
        self.assertTrue(value["warnings"])

    def test_bad_sibling_is_skipped(self):
        data = packed({"bad.pdf": b"corrupt", "good.md": "Lesson"})
        result = read("zip", data)
        self.assertTrue(result["warnings"])
        self.assertEqual("Lesson", result["blocks"][0]["text"])

    def test_long_text_no_gaps(self):
        original = "文" * 59999 + "  \n" + "notes" * 14500
        pieces = []
        cursor = 0
        while cursor is not None:
            page = read("md", original.encode(), offset=cursor)
            self.assertEqual([cursor > 0], [b["continuation"] for b in page["blocks"]])
            pieces.extend(b["text"] for b in page["blocks"])
            self.assertTrue(page["nextOffset"] is None or page["nextOffset"] > cursor)
            cursor = page["nextOffset"]
        self.assertEqual(original, "".join(pieces))

    def test_same_sheet_continuation_then_independent_row(self):
        # Same label and kind throughout, including an independent row after the split.
        row = "字" * 59999 + "  尾"
        sheet = "<sheet>" + "".join("<row><c><v>" + s + "</v></c></row>"
                                    for s in [row, "下行", "再一行"]) + "</sheet>"
        data = packed({"xl/worksheets/sheet1.xml": sheet})
        first = read("xlsx", data)
        second = read("xlsx", data, offset=first["nextOffset"])
        self.assertEqual(second, read("xlsx", data, offset=first["nextOffset"]))
        blocks = first["blocks"] + second["blocks"]
        self.assertEqual(1, len({(b["source"], b["kind"]) for b in blocks}))
        self.assertEqual([False, True, False], [b["continuation"] for b in blocks])
        joined = "".join(("" if i == 0 or b["continuation"] else "\n") + b["text"]
                         for i, b in enumerate(blocks))
        self.assertEqual(row + "\n下行\n再一行", joined)

    def test_strip_before_split_only(self):
        data = "\ufeff \t\r\n甲  \r\n\r乙\t 丙 \u3000".encode()
        block = read("txt", data)["blocks"][0]
        self.assertFalse(block["continuation"])
        self.assertEqual("甲  \n\n乙\t 丙", block["text"])
        with self.assertRaises(ValueError):
            read("txt", b" \t\r\n")
        self.assertFalse(read("png", LESSON.read_bytes())["blocks"][0]["continuation"])

    def test_malformed_csv_does_not_discard_other_files(self):
        page = read("zip", packed({"a.csv": '"unterminated', "b.md": "Lesson"}))
        self.assertEqual("Lesson", page["blocks"][0]["text"])
        self.assertTrue(page["warnings"])

    def test_last_failed_image_ends_batch_with_warning(self):
        data = packed({f"{i}.png": b"bad" for i in range(4)})
        page = read("zip", data, offset=3)
        self.assertEqual([], page["blocks"])
        self.assertTrue(page["warnings"])
        self.assertIsNone(page["nextOffset"])

    def test_resume(self):
        data = packed({f"{i}.png": b"bad" for i in range(4)} | {"z.txt":"Lesson"})
        result = read("zip", data)
        self.assertEqual(3, result["nextOffset"])
        self.assertEqual("Lesson", read("zip", data, offset=3)["blocks"][0]["text"])

    def test_sort_merge_and_noise_filter(self):
        from service import filter_courseware_rows, format_result, sort_and_merge_rows
        def box(x0, y0, x1, y1):
            return [[x0, y0], [x1, y0], [x1, y1], [x0, y1]]
        # Same-line table cells should merge left-to-right with spacing; stacked lines stay separate.
        rows = [
            (box(200, 10, 280, 30), "业务规则", 0.96),
            (box(10, 12, 70, 30), "需求", 0.98),
            (box(10, 32, 120, 50), "SHENZHEN", 0.95),
            (box(10, 100, 40, 120), "u", 0.25),
            (box(50, 100, 90, 120), "   ", 0.0),
        ]
        filtered = filter_courseware_rows(rows, handwritten=False)
        merged = sort_and_merge_rows(filtered)
        result = format_result(merged)
        self.assertEqual("需求  业务规则\nSHENZHEN", result["text"])
        self.assertEqual(0.95, result["confidence"])
        self.assertEqual([], result["reviewLines"])
        # Pure illustration noise (only <=2-char low-confidence fragments) should be dropped.
        self.assertEqual([], filter_courseware_rows([(box(0, 0, 20, 20), "门", 0.77)], handwritten=False))
        # Single high-confidence label is preserved.
        self.assertEqual(1, len(filter_courseware_rows([(box(0, 0, 20, 20), "是", 0.95)], handwritten=False)))


if __name__ == "__main__":
    unittest.main(verbosity=2)
