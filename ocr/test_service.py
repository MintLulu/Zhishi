"""Run against an isolated local service with OCR_TOKEN set."""
import io
import json
import os
import unittest
from pathlib import Path
import urllib.request
from urllib.error import HTTPError
from PIL import Image, ImageDraw, ImageFont


def send(image, token=None, fmt="PNG", details=False):
    data = io.BytesIO()
    image.save(data, fmt, quality=65)
    req = urllib.request.Request("http://127.0.0.1:8091/v1/recognize", data=data.getvalue(),
        headers={"Authorization": "Bearer " + (token or os.environ["OCR_TOKEN"]),
                 "Content-Type": "image/" + fmt.lower()})
    with urllib.request.urlopen(req, timeout=25) as result:
        payload = json.load(result)
        return payload if details else payload["text"]


class TestOCR(unittest.TestCase):
    def setUp(self):
        self.page = Image.new("RGB", (780, 130), "white")
        font = ImageFont.truetype(os.environ.get("OCR_TEST_FONT", "C:/Windows/Fonts/msyh.ttc"), 45)
        ImageDraw.Draw(self.page).text((24, 24), "计算机网络 Computer Network", fill="black", font=font)

    def test_bilingual(self):
        for page, fmt in [(self.page, "PNG"), (self.page.rotate(180), "JPEG")]:
            text = send(page, fmt=fmt).lower().replace(" ", "")
            self.assertIn("计算机网络", text)
            self.assertIn("computernetwork", text)

    def test_review_threshold_and_numbering(self):
        from service import format_result
        rows = [(None, "标题", 0.85), (None, " ", 0.9),
                (None, "  Computer Network ", 0.84), (None, "小字", 0.62)]
        result = format_result(rows)
        self.assertEqual("标题\nComputer Network\n小字", result["text"])
        self.assertEqual(3, result["lines"])
        self.assertEqual([2, 3], result["reviewLines"])
        self.assertEqual(0.62, result["confidence"])

    def test_review_metadata(self):
        result = send(self.page, details=True)
        self.assertEqual(len(result["text"].splitlines()), result["lines"])
        self.assertEqual(sorted(set(result["reviewLines"])), result["reviewLines"])
        self.assertTrue(all(1 <= n <= result["lines"] for n in result["reviewLines"]))

    def test_tight_banner(self):
        with Image.open(Path(__file__).resolve().parents[1] / "scripts/fixtures/match.png") as page:
            self.assertEqual("buyexamanswers", "".join(send(page).lower().split()))

    def test_unauthorized(self):
        with self.assertRaises(HTTPError) as error:
            send(self.page, "bad")
        self.assertEqual(401, error.exception.code)

    def test_empty(self):
        with self.assertRaises(HTTPError) as error:
            send(Image.new("RGB", (300, 80), "white"))
        self.assertEqual(422, error.exception.code)


if __name__ == "__main__":
    unittest.main()
