"""Internal, single-worker Chinese/English OCR. No uploads or transcripts on disk."""
import csv
import zipfile
import io
import os
import secrets
import threading

import cv2
import numpy as np
from fastapi import FastAPI, HTTPException, Request
from PIL import Image, ImageOps
from rapidocr_onnxruntime import RapidOCR
from starlette.concurrency import run_in_threadpool

from courseware_formats import DOCS, IMAGES, MB, ExtractionError, ET, pdf, xlrd
from courseware import MODES, extract

TOKEN = os.environ["OCR_TOKEN"].encode()
if len(TOKEN) < 32:
    raise RuntimeError("OCR_TOKEN must be at least 32 bytes")
app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slot = threading.BoundedSemaphore(1)
cv2.setNumThreads(1)
engine = RapidOCR(intra_op_num_threads=1, inter_op_num_threads=1)


def _is_cjk(ch):
    code = ord(ch)
    return 0x4E00 <= code <= 0x9FFF or 0x3400 <= code <= 0x4DBF or 0x3000 <= code <= 0x303F or 0xFF00 <= code <= 0xFFEF


def _box_rect(box):
    xs = [pt[0] for pt in box]
    ys = [pt[1] for pt in box]
    x0, x1, y0, y1 = min(xs), max(xs), min(ys), max(ys)
    return x0, y0, x1, y1, (y0 + y1) / 2.0, max(y1 - y0, 1.0)


def sort_and_merge_rows(rows):
    """Order detected boxes top-to-bottom, left-to-right, and merge same-line segments."""
    if not rows or any(r[0] is None for r in rows):
        return rows
    items = []
    for box, raw, score in rows:
        text = " ".join(raw.splitlines()).strip()
        if not text:
            continue
        x0, y0, x1, y1, cy, h = _box_rect(box)
        items.append((cy, x0, x1, y0, y1, h, text, float(score), box))
    if not items:
        return []
    items.sort(key=lambda item: (item[0], item[1]))
    groups = []
    for item in items:
        cy, _, _, y0, y1, h, _, _, _ = item
        placed = False
        for group in reversed(groups):
            mean_cy = sum(g[0] for g in group) / len(group)
            mean_h = sum(g[5] for g in group) / len(group)
            tol = 0.45 * min(h, mean_h)
            if abs(cy - mean_cy) <= tol:
                # Never merge boxes that substantially overlap horizontally (stacked lines).
                horizontally_stacked = any(
                    min(item[2], g[2]) - max(item[1], g[1]) > 0.35 * min(item[2] - item[1], g[2] - g[1])
                    for g in group
                )
                if not horizontally_stacked:
                    group.append(item)
                    placed = True
                    break
        if not placed:
            groups.append([item])
    groups.sort(key=lambda g: (sum(x[0] for x in g) / len(g), min(x[1] for x in g)))
    merged = []
    for group in groups:
        group.sort(key=lambda x: x[1])
        parts = [group[0][6]]
        prev_x1, prev_h, prev_text = group[0][2], group[0][5], group[0][6]
        for seg in group[1:]:
            gap = seg[1] - prev_x1
            avg_h = (prev_h + seg[5]) / 2.0
            text = seg[6]
            if gap > 1.2 * avg_h:
                sep = "  "
            elif gap > 0.35 * avg_h:
                sep = " "
            elif prev_text and text and _is_cjk(prev_text[-1]) and _is_cjk(text[0]):
                sep = ""
            else:
                sep = " "
            parts.append(sep + text)
            prev_x1 = max(prev_x1, seg[2])
            prev_h = seg[5]
            prev_text = text
        merged.append((group[0][8], "".join(parts), min(x[7] for x in group)))
    return merged


def filter_courseware_rows(rows, handwritten=False):
    """Drop low-confidence OCR noise from decorative graphics without altering moderation."""
    min_score = 0.35 if handwritten else 0.50
    kept = []
    for box, raw, score in rows:
        text = " ".join(raw.splitlines()).strip()
        if not text or not any(c.isalnum() for c in text):
            continue
        score = float(score)
        if score < min_score:
            continue
        compact = "".join(ch for ch in text if not ch.isspace())
        if len(compact) <= 1 and not handwritten:
            if _is_cjk(compact) and score < 0.65:
                continue
            if not _is_cjk(compact) and score < 0.80:
                continue
        kept.append((box, text, score))
    if not kept:
        return []
    if not handwritten and all(len("".join(r[1].split())) <= 2 for r in kept) and max(r[2] for r in kept) < 0.85:
        return []
    return kept


def format_result(rows):
    # One returned line per nonempty region so clients can highlight by line number.
    lines, review, scores = [], [], []
    for _, raw, score in rows:
        line = " ".join(raw.splitlines()).strip()
        if not line:
            continue
        score = float(score)
        lines.append(line)
        scores.append(score)
        if score < 0.85:
            review.append(len(lines))
    text = "\n".join(lines)
    if not any(c.isalnum() for c in text) or len(text) > 32000:
        raise HTTPException(422)
    # Keep the conservative minimum over kept nonempty regions.
    return {"text": text, "lines": len(lines), "confidence": min(scores),
            "reviewLines": review}


def recognize(data):
    try:
        with Image.open(io.BytesIO(data), formats=["PNG", "JPEG"]) as image:
            if image.width * image.height > 12_000_000 or min(image.size) < 8:
                raise HTTPException(422)
            rgba = ImageOps.exif_transpose(image).convert("RGBA")
            page = Image.new("RGB", rgba.size, "white")
            page.paste(rgba, mask=rgba.getchannel("A"))
            pixels = cv2.cvtColor(np.asarray(page), cv2.COLOR_RGB2BGR)
        rows, _ = engine(pixels, text_score=0)
        # Tight banners may leave too little margin for the text detector.
        if not rows and max(pixels.shape[:2]) <= 2400:
            padded = cv2.copyMakeBorder(pixels, 40, 40, 40, 40, cv2.BORDER_CONSTANT,
                                        value=(255, 255, 255))
            rows, _ = engine(padded, text_score=0)
        if not rows:
            raise HTTPException(422)
        return format_result(rows)
    except HTTPException:
        raise
    except Exception:
        raise HTTPException(503) from None


@app.get("/health")
def health():
    return {"ready": True}


@app.post("/v1/recognize")
async def upload(request: Request):
    if not secrets.compare_digest(request.headers.get("authorization", "").encode(), b"Bearer " + TOKEN):
        raise HTTPException(401)
    if request.headers.get("content-type") not in ("image/png", "image/jpeg"):
        raise HTTPException(415)
    if not slot.acquire(blocking=False):
        raise HTTPException(429)
    try:
        data = bytearray()
        async for chunk in request.stream():
            if len(data) + len(chunk) > 5 * 1024 * 1024:
                raise HTTPException(413)
            data.extend(chunk)
        return await run_in_threadpool(recognize, data)
    finally:
        slot.release()




def rejoin_fragments(pixels, rows):
    # Retry a short horizontal strip only when the detector split an uncertain line.
    if not 2 <= len(rows) <= 12 or min(r[2] for r in rows) >= 0.85:
        return rows
    boxes = np.array([r[0] for r in rows])
    top, bottom = boxes[:, :, 1].min(1), boxes[:, :, 1].max(1)
    if top.max() >= bottom.min() or bottom.max() - top.min() < pixels.shape[0] * 0.45:
        return rows
    if not 1.6 <= pixels.shape[1] / pixels.shape[0] <= 12:
        return rows
    combined, _ = engine(pixels, use_det=False, use_cls=False, text_score=0)
    if combined and combined[0][1] > max(0.8, sum(r[2] for r in rows) / len(rows)):
        return [(None, combined[0][0], combined[0][1])]
    return rows


def _pad_thin_strip(pixels):
    # Prevent limit_type='min' from over-stretching narrow banners to huge widths.
    h, w = pixels.shape[:2]
    if h < 140 and w > h * 4:
        pad = (160 - h) // 2
        return cv2.copyMakeBorder(pixels, pad, pad, 40, 40, cv2.BORDER_CONSTANT,
                                  value=(255, 255, 255))
    return pixels


def courseware_ocr(pixels, handwritten=False):
    threshold = 0.35 if handwritten else 0.50
    work = pixels if handwritten else _pad_thin_strip(pixels)
    rows, _ = engine(work, text_score=threshold)
    if not rows:
        padded = cv2.copyMakeBorder(work, 40, 40, 40, 40, cv2.BORDER_CONSTANT,
                                    value=(255, 255, 255))
        rows, _ = engine(padded, text_score=threshold)
    if not rows:
        raise HTTPException(422)
    if handwritten:
        rows = rejoin_fragments(pixels, rows)
    rows = filter_courseware_rows(rows, handwritten=handwritten)
    if not rows:
        raise HTTPException(422)
    return format_result(sort_and_merge_rows(rows))


@app.post("/v1/extract")
async def parse_courseware(request: Request, ext: str, mode: str = "AUTO", offset: int = 0):
    if not secrets.compare_digest(request.headers.get("authorization", "").encode(), b"Bearer " + TOKEN):
        raise HTTPException(401)
    if ext not in DOCS | IMAGES or mode not in MODES or not 0 <= offset <= 500000:
        raise HTTPException(400)
    if not slot.acquire(blocking=False):
        raise HTTPException(429)
    try:
        data = bytearray()
        async for chunk in request.stream():
            if len(data) + len(chunk) > (5 if ext in IMAGES else 20) * MB:
                raise HTTPException(413)
            data.extend(chunk)
        try:
            return await run_in_threadpool(extract, ext, bytes(data), mode, offset, courseware_ocr)
        except ExtractionError as exc:
            raise HTTPException(422, detail=str(exc)) from None
        except (ValueError, KeyError, OSError, csv.Error, zipfile.BadZipFile, ET.ParseError,
                pdf.PdfiumError, xlrd.biffh.XLRDError, Image.DecompressionBombError):
            raise HTTPException(422, detail="FILE_INVALID") from None
        except Exception:
            raise HTTPException(503, detail="OCR_UNAVAILABLE") from None
    finally:
        slot.release()
