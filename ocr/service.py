"""Internal, single-worker Chinese/English OCR. No uploads or transcripts on disk."""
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

TOKEN = os.environ["OCR_TOKEN"].encode()
if len(TOKEN) < 32:
    raise RuntimeError("OCR_TOKEN must be at least 32 bytes")
app = FastAPI(docs_url=None, redoc_url=None, openapi_url=None)
slot = threading.BoundedSemaphore(1)
cv2.setNumThreads(1)
engine = RapidOCR(intra_op_num_threads=1, inter_op_num_threads=1)


def format_result(rows):
    # One returned line per nonempty region so clients can highlight by line number.
    lines, review = [], []
    for _, raw, score in rows:
        line = " ".join(raw.splitlines()).strip()
        if not line:
            continue
        lines.append(line)
        if score < 0.85:
            review.append(len(lines))
    text = "\n".join(lines)
    if not any(c.isalnum() for c in text) or len(text) > 32000:
        raise HTTPException(422)
    # Keep the conservative minimum for image moderation, including uncertain regions.
    return {"text": text, "lines": len(lines), "confidence": min(float(r[2]) for r in rows),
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
