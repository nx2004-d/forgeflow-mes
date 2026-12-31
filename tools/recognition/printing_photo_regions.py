"""Suggest locally indexed artwork per photo region for operator review."""

import argparse
import base64
from contextlib import closing
import io
import json
from pathlib import Path
import re
import sqlite3
import sys
import time
import warnings

import cv2
import numpy as np
from PIL import Image, ImageOps

from business_image_index import BLACK_WHITE_ARCHIVE, ORDER_MIN_GEOMETRIC_INLIERS, VERSION, BusinessImageIndex

MAX_SOURCE_BYTES = 10 * 1024 * 1024
MAX_JSON_BYTES = 14 * 1024 * 1024
MAX_IMAGE_PIXELS = 40_000_000
MAX_SIDE = 1500
MAX_REGIONS = 5
MAX_PROPOSALS = 3
DEADLINE_SECONDS = 24
MAX_SCOPE_CODES = 160
MAX_REFERENCES_PER_CODE = 3
MAX_SCOPE_REFERENCES = 320
SCOPE_SECONDS_PER_REGION = 3
DESIGN = re.compile(r'(?:[0-9]{6}[A-Z][0-9]{2,3}|[A-Z][0-9]{2}-[0-9]{4}|B[0-9]{5}[A-Z]?)')


class ReadOnlyOrderIndex(BusinessImageIndex):
    """Bind the existing query methods without refreshing metadata or writing the index."""

    def __init__(self, path):
        config = json.loads(path.read_text(encoding='utf-8-sig'))
        source = next(entry['path'] for entry in config['roots'] if entry['id'] == BLACK_WHITE_ARCHIVE)
        index_dir = Path(config['indexDir'])
        source_dir = Path(source)
        if not index_dir.is_absolute() or not source_dir.is_absolute():
            raise ValueError('Index config must use server-owned absolute paths')
        self.max_pixels = MAX_IMAGE_PIXELS
        self.db = sqlite3.connect((index_dir.resolve() / 'images.sqlite3').as_uri() + '?mode=ro', uri=True, timeout=1)
        self.db.row_factory = sqlite3.Row
        try:
            self.db.execute('PRAGMA query_only=ON')
            indexed = self.db.execute('SELECT path FROM roots WHERE root_id=? AND active=1 AND available=1',
                                      (BLACK_WHITE_ARCHIVE,)).fetchone()
            ready = self.db.execute("SELECT 1 FROM assets WHERE root_id=? AND feature_state='READY' AND feature_version=? LIMIT 1",
                                    (BLACK_WHITE_ARCHIVE,VERSION)).fetchone()
            if not ready or not indexed or Path(indexed['path']).resolve() != source_dir.resolve():
                raise ValueError('Required artwork index unavailable')
        except Exception:
            self.close()
            raise

    def scoped_references(self, designs):
        if not designs:
            return []
        slots = ','.join('?' for _ in designs)
        scope_order = {design: position for position, design in enumerate(designs)}
        rows = self.db.execute(f'''
            WITH ranked AS (
                SELECT t.token, t.asset_id, ROW_NUMBER() OVER (
                    PARTITION BY t.token ORDER BY a.mtime_ns DESC, a.asset_id
                ) AS position
                FROM asset_design_tokens t JOIN assets a USING (asset_id)
                WHERE t.token IN ({slots}) AND a.root_id=?
                    AND a.feature_state='READY' AND a.feature_version=?
            )
            SELECT token, asset_id, position FROM ranked WHERE position<=?
            ''', (*designs, BLACK_WHITE_ARCHIVE, VERSION, MAX_REFERENCES_PER_CODE)).fetchall()
        # Try one reference per design in the caller's order before revisiting versions.
        rows.sort(key=lambda row: (row['position'], scope_order[row['token']]))
        references = {}
        for row in rows:
            if row['asset_id'] not in references and len(references) == MAX_SCOPE_REFERENCES:
                continue
            references.setdefault(row['asset_id'], []).append(row['token'])
        if not references:
            return []
        slots = ','.join('?' for _ in references)
        assets = {row['asset_id']: row for row in self.db.execute(
            f'SELECT * FROM assets WHERE asset_id IN ({slots})', tuple(references))}
        return [(assets[asset_id], designs) for asset_id, designs in references.items() if asset_id in assets]


def candidate_designs(request):
    codes = request.get('candidateDesignNos', [])
    if not isinstance(codes, list) or len(codes) > MAX_SCOPE_CODES:
        raise ValueError('Invalid candidate design scope')
    if any(not isinstance(code, str) or not DESIGN.fullmatch(code) for code in codes):
        raise ValueError('Invalid candidate design number')
    return list(dict.fromkeys(codes))


def load_photo(request):
    encoded = request.get('imageBase64') if isinstance(request, dict) else None
    if not isinstance(encoded, str) or len(encoded) > MAX_JSON_BYTES:
        raise ValueError('Invalid photo request')
    payload = base64.b64decode(encoded, validate=True)
    if not payload or len(payload) > MAX_SOURCE_BYTES:
        raise ValueError('Invalid photo size')
    with warnings.catch_warnings():
        warnings.simplefilter('error', Image.DecompressionBombWarning)
        with Image.open(io.BytesIO(payload)) as source:
            if source.format not in ('JPEG', 'PNG') or source.width * source.height > MAX_IMAGE_PIXELS:
                raise ValueError('Unsupported photo')
            if source.format == 'JPEG':
                source.draft('RGB', (MAX_SIDE, MAX_SIDE))
            oriented = ImageOps.exif_transpose(source).convert('RGB')
            oriented.thumbnail((MAX_SIDE, MAX_SIDE))
            return oriented


def crop_boxes(photo):
    """Find separated areas of ink/edges. Boxes are query areas, never design counts."""
    width, height = photo.size
    all_pixels = [(0, 0, width, height)]
    if min(width, height) < 64:
        return all_pixels

    rgb = np.asarray(photo)
    gray = cv2.cvtColor(rgb, cv2.COLOR_RGB2GRAY)
    lab = cv2.cvtColor(rgb, cv2.COLOR_RGB2LAB).astype(np.int16)
    border = np.concatenate((lab[0],lab[-1],lab[:,0],lab[:,-1]), axis=0)
    background = np.median(border, axis=0).astype(np.int16)
    distance = np.max(np.abs(lab - background), axis=2)
    edges = cv2.Canny(gray, 50, 140)
    foreground = (distance >= 28).astype(np.uint8) * 255
    mask = edges if np.count_nonzero(foreground) > 0.42 * width * height else cv2.bitwise_or(foreground,edges)

    for ratio in (0.05, 0.033):
        side = min(75, max(5, int(min(width, height) * ratio)))
        grouping = cv2.dilate(mask, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (side,side)))
        contours, _ = cv2.findContours(grouping, cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
        candidates = []
        for shape in contours:
            left, top, w, h = cv2.boundingRect(shape)
            if w < width * 0.07 or h < height * 0.07 or w*h < width*height * 0.012 or w*h > width*height * 0.75:
                continue
            if np.count_nonzero(mask[top:top+h,left:left+w]) < max(30, w*h * 0.008):
                continue
            pad_x = max(3,int(w * .065))
            pad_y = max(3,int(h * .065))
            candidates.append((max(0,left-pad_x),max(0,top-pad_y),min(width,left+w+pad_x),min(height,top+h+pad_y)))
        if 2 <= len(candidates) <= MAX_REGIONS and not overlapping(candidates):
            return sorted(candidates,key=lambda area: (area[1]//max(1,height//8),area[0],area[1]))
    return all_pixels


def overlapping(boxes):
    for i, (x0,y0,x1,y1) in enumerate(boxes):
        for left,top,right,bottom in boxes[i+1:]:
            intersection = max(0,min(x1,right)-max(x0,left)) * max(0,min(y1,bottom)-max(y0,top))
            if intersection > 0.1 * min((x1-x0)*(y1-y0),(right-left)*(bottom-top)):
                return True
    return False


def scoped_proposals(index, cropped, references, deadline):
    if not references:
        return []
    with cropped.copy() as thumbnail:
        thumbnail.thumbnail((640, 640))
        gray = cv2.cvtColor(np.asarray(thumbnail), cv2.COLOR_RGB2GRAY)
    if float(gray.std()) < 3:
        return []
    queries = [index._orb(gray), index._orb(cv2.flip(gray, 1))]
    if max(len(descriptors) for _, descriptors in queries) < 4:
        return []

    proposals = {}
    for reference, designs in references:
        if time.monotonic() >= deadline:
            break
        inliers = index._refine_match(queries, (0, reference))['geometricInliers']
        if inliers >= ORDER_MIN_GEOMETRIC_INLIERS:
            for design in designs:
                proposals[design] = max(proposals.get(design, 0), inliers)
    ranked = sorted(proposals.items(), key=lambda item: -item[1])
    return [{'designNo': design, 'geometricInliers': inliers} for design, inliers in ranked[:MAX_PROPOSALS]]


def global_proposals(index, cropped):
    with io.BytesIO() as encoded:
        cropped.save(encoded,'PNG')
        request = {'imageBase64': base64.b64encode(encoded.getvalue()).decode('ascii'),
                   'orderCandidates': True, 'limit': MAX_PROPOSALS * 2, 'refineLimit': 64}
    proposals = {}
    for item in index.shortlist(request).get('items', []):
        inliers = item.get('geometricInliers', 0)
        if type(inliers) is not int or inliers < ORDER_MIN_GEOMETRIC_INLIERS:
            continue
        for design in item.get('designNos', []):
            if not isinstance(design, str) or not DESIGN.fullmatch(design) or design in proposals:
                continue
            proposals[design] = {'designNo': design, 'geometricInliers': inliers}
            if len(proposals) >= MAX_PROPOSALS:
                return list(proposals.values())
    return list(proposals.values())


def analyze(index, photo, deadline, references=()):
    result = []
    width,height = photo.size
    for x0,y0,x1,y1 in crop_boxes(photo):
        if time.monotonic() >= deadline:
            raise TimeoutError('Photo matching deadline')
        with photo.crop((x0,y0,x1,y1)) as cropped:
            scope_deadline = min(time.monotonic() + SCOPE_SECONDS_PER_REGION, deadline - 2)
            recommendations = scoped_proposals(index, cropped, references, scope_deadline)
            if not recommendations:
                recommendations = global_proposals(index, cropped)
        result.append({'x': round(x0/width,6), 'y': round(y0/height,6),
                       'width': round((x1-x0)/width,6), 'height': round((y1-y0)/height,6),
                       'proposals': recommendations})
    if time.monotonic() >= deadline:
        raise TimeoutError('Photo matching deadline')
    return {'status': 'OK' if any(r['proposals'] for r in result) else 'NO_MATCH', 'regions': result}


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--config', type=Path, required=True)
    args = cli.parse_args()
    try:
        deadline = time.monotonic() + DEADLINE_SECONDS
        request = sys.stdin.buffer.read(MAX_JSON_BYTES + 1)
        if len(request) > MAX_JSON_BYTES or not args.config.is_absolute():
            raise ValueError('Invalid worker request')
        request = json.loads(request)
        designs = candidate_designs(request)
        with load_photo(request) as photo, closing(ReadOnlyOrderIndex(args.config)) as index:
            result = analyze(index, photo, deadline, index.scoped_references(designs))
    except Exception:
        result = {'status': 'UNAVAILABLE', 'regions': []}
    print(json.dumps(result, separators=(',',':')))


if __name__ == '__main__':
    main()
