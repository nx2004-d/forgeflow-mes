"""Local OpenCV SIFT retrieval. JSON stdin/stdout, no credentials or network."""
import base64
import concurrent.futures
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import threading

import cv2
import numpy as np
from PIL import Image, ImageOps

cv2.setNumThreads(1)
Image.MAX_IMAGE_PIXELS = 100_000_000


def contour_mask(contour):
    moments = cv2.moments(contour)
    if moments['m00'] <= 0:
        return None
    center = np.float32([moments['m10'] / moments['m00'], moments['m01'] / moments['m00']])
    angle = .5 * np.arctan2(2 * moments['mu11'], moments['mu20'] - moments['mu02'])
    points = contour.reshape(-1, 2).astype(np.float32) - center
    rotation = np.float32([[np.cos(angle), np.sin(angle)], [-np.sin(angle), np.cos(angle)]])
    points = points @ rotation.T
    extent = np.max(np.abs(points))
    if extent < 2:
        return None
    points = np.int32(np.rint(points * (29 / extent) + 32)).reshape(-1, 1, 2)
    canvas = np.zeros((64, 64), np.uint8)
    cv2.drawContours(canvas, [points], -1, 1, cv2.FILLED)
    return canvas


def shape_masks(gray, photograph=False):
    masks = []
    thresholds = range(50, 201, 20) if photograph else [180, 245]
    for threshold in thresholds:
        binary = cv2.threshold(cv2.GaussianBlur(gray, (3, 3), 0) if photograph else gray,
                               threshold, 255, cv2.THRESH_BINARY_INV)[1]
        binary = cv2.morphologyEx(binary, cv2.MORPH_CLOSE, np.ones((3, 3), np.uint8))
        contours, _ = cv2.findContours(binary, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
        for contour in contours:
            area = cv2.contourArea(contour)
            x, y, width, height = cv2.boundingRect(contour)
            minimum = .012 if photograph else .002
            if not minimum * gray.size < area < .45 * gray.size or min(width, height) < 20:
                continue
            if x <= 1 or y <= 1 or x + width >= gray.shape[1] - 1 or y + height >= gray.shape[0] - 1:
                continue
            mask = contour_mask(contour)
            if mask is not None:
                masks.append(mask)
    return np.asarray(masks, dtype=np.uint8).reshape(-1, 64, 64)


def reference_shapes(path, cache):
    path = Path(path)
    stat = path.stat()
    identity = f'shape-v1:{path}:{stat.st_size}:{stat.st_mtime_ns}'
    target = cache / ('shape-' + hashlib.sha256(identity.encode()).hexdigest() + '.npz')
    if target.exists():
        with np.load(target, allow_pickle=False) as saved:
            return saved['masks']
    with Image.open(path) as source:
        source.draft('L', (1600, 1600))
        image = ImageOps.exif_transpose(source).convert('L')
        image.thumbnail((1600, 1600))
        masks = shape_masks(np.asarray(image))
    descriptor, name = tempfile.mkstemp(dir=cache, suffix='.npz')
    try:
        with os.fdopen(descriptor, 'wb') as output:
            np.savez_compressed(output, masks=masks)
        os.replace(name, target)
    finally:
        Path(name).unlink(missing_ok=True)
    return masks


def silhouette_search(gray, entries, cache):
    masks = shape_masks(gray, photograph=True)
    if not len(masks):
        return []
    queries = np.concatenate([masks, masks[:, ::-1, :], masks[:, :, ::-1], masks[:, ::-1, ::-1]])
    flat = queries.reshape(len(queries), -1).astype(np.float32)
    sizes = flat.sum(axis=1)

    def compare(entry):
        try:
            refs = reference_shapes(entry['referencePath'], cache)
        except (OSError, ValueError, cv2.error):
            return None
        if not len(refs):
            return None
        refs = refs.reshape(len(refs), -1).astype(np.float32)
        intersection = flat @ refs.T
        union = sizes[:, None] + refs.sum(axis=1)[None, :] - intersection
        scores = intersection / np.maximum(union, 1)
        best = np.unravel_index(np.argmax(scores), scores.shape)
        score = float(scores[best])
        mirrored = best[0] // len(masks) in (1, 2)
        return dict(entry, shapeScore=score, inliers=0, inlierRatio=score, mirrored=mirrored) if score >= .80 else None

    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as workers:
        results = [result for result in workers.map(compare, entries) if result is not None]
    results.sort(key=lambda entry: entry['shapeScore'], reverse=True)
    selected = {}
    for entry in results:
        selected.setdefault(entry['workorderId'], entry)
    return list(selected.values())[:5]


def features(path, cache):
    path = Path(path)
    stat = path.stat()
    identity = f"sift-v2:{path}:{stat.st_size}:{stat.st_mtime_ns}"
    target = cache / (hashlib.sha256(identity.encode()).hexdigest() + '.npz')
    if target.exists():
        with np.load(target, allow_pickle=False) as saved:
            return saved['points'], saved['descriptors']
    with Image.open(path) as source:
        source.draft('L', (2400, 2400))
        image = ImageOps.exif_transpose(source).convert('L')
        image.thumbnail((2400, 2400))
        gray = np.asarray(image)
    keys, descriptors = cv2.SIFT_create(nfeatures=4000, contrastThreshold=.02).detectAndCompute(gray, None)
    points = np.float32([key.pt for key in keys]).reshape(-1, 2)
    if descriptors is None:
        descriptors = np.empty((0, 128), dtype=np.float32)
    descriptor, name = tempfile.mkstemp(dir=cache, suffix='.npz')
    try:
        with os.fdopen(descriptor, 'wb') as output:
            np.savez_compressed(output, points=points, descriptors=descriptors)
        os.replace(name, target)
    finally:
        Path(name).unlink(missing_ok=True)
    return points, descriptors


def reference_files(request):
    entries = []
    root = Path(request['blackWhiteRoot']) if request.get('blackWhiteRoot') else None
    # Match complete design tokens, including filenames containing a second design number.
    by_design = {}
    for order in request['orders']:
        design = str(order.get('designNo') or '').strip().upper().lstrip('#')
        if design:
            by_design.setdefault(design, []).append(int(order['workorderId']))
    if root and root.is_dir():
        for path in sorted(root.rglob('*')):
            if path.suffix.lower() not in ('.jpg', '.jpeg', '.png') or path.is_symlink():
                continue
            tokens = re.findall(r'[A-Z0-9]+', path.stem.upper())
            for token in set(tokens).intersection(by_design):
                for order in by_design[token]:
                    entries.append({'workorderId': order, 'referencePath': str(path.resolve()), 'referenceName': path.name})
    art_root = Path(request['artworkRoot']).resolve()
    for artwork in request['artworks']:
        path = (art_root / artwork['storageKey']).resolve()
        if path.is_relative_to(art_root) and path.is_file():
            entries.append({'workorderId': int(artwork['workorderId']), 'referencePath': str(path),
                            'referenceName': path.name, 'artworkId': artwork['artworkId']})
    return entries


def search(request):
    cache = Path(request['cacheRoot'])
    cache.mkdir(parents=True, exist_ok=True)
    entries = reference_files(request)
    if request.get('indexOnly'):
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as workers:
            list(workers.map(lambda entry: features(entry['referencePath'], cache), entries))
        return {'indexed': len(entries)}
    with Image.open(io.BytesIO(base64.b64decode(request['image']))) as source:
        image = ImageOps.exif_transpose(source).convert('L')
        image.thumbnail((1600, 1600))
        gray = np.asarray(image)
    silhouettes = silhouette_search(gray, entries, cache)
    if silhouettes:
        return {'matches': silhouettes, 'searchedReferences': len(entries), 'unreadableReferences': 0}
    sift = cv2.SIFT_create(nfeatures=4000, contrastThreshold=.02)
    query_features = []
    for mirrored in (False, True):
        view = cv2.flip(gray, 1) if mirrored else gray
        keys, descriptors = sift.detectAndCompute(view, None)
        if descriptors is not None and len(descriptors) >= 4:
            query_features.append((mirrored, np.float32([key.pt for key in keys]), descriptors))
    local = threading.local()

    def compare(entry):
        if not hasattr(local, 'queries'):
            local.queries = []
            for mirrored, points, descriptors in query_features:
                matcher = cv2.FlannBasedMatcher(dict(algorithm=1, trees=5), dict(checks=80))
                matcher.add([descriptors])
                matcher.train()
                local.queries.append((mirrored, points, matcher))
        try:
            points, descriptors = features(entry['referencePath'], cache)
        except (OSError, ValueError, cv2.error):
            return [], 1
        if len(descriptors) < 8:
            return [], 0
        found = []
        for mirrored, query_points, matcher in local.queries:
            matches = matcher.knnMatch(descriptors, k=2)
            good = [pair[0] for pair in matches if len(pair) == 2 and pair[0].distance < .8 * pair[1].distance]
            # Unique points provide shortlist evidence; the vision model must verify the full drawings.
            unique = {}
            for match in sorted(good, key=lambda match: match.distance):
                unique.setdefault(match.trainIdx, match)
            good = list(unique.values())
            if len(good) < 8:
                continue
            ref_points = np.float32([points[match.queryIdx] for match in good])
            dst_points = np.float32([query_points[match.trainIdx] for match in good])
            homography, mask = cv2.findHomography(ref_points, dst_points, cv2.RANSAC, 4.0, maxIters=3000)
            if homography is None or mask is None:
                continue
            inliers = mask.ravel().astype(bool)
            count = int(inliers.sum())
            coverage = cv2.contourArea(cv2.convexHull(dst_points[inliers])) / float(gray.size) if count >= 4 else 0
            if count >= 6 and coverage >= .003:
                found.append(dict(entry, inliers=count, inlierRatio=count / len(good), mirrored=mirrored))
        return found, 0

    results = []
    unreadable = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as workers:
        for found, skipped in workers.map(compare, entries):
            results.extend(found)
            unreadable += skipped
    results.sort(key=lambda entry: (entry['inliers'], entry['inlierRatio']), reverse=True)
    selected = {}
    for entry in results:
        selected.setdefault(entry['workorderId'], entry)
    return {'matches': list(selected.values())[:5], 'searchedReferences': len(entries), 'unreadableReferences': unreadable}


if __name__ == '__main__':
    try:
        print(json.dumps(search(json.load(sys.stdin)), ensure_ascii=False))
    except Exception as error:
        print(json.dumps({'error': type(error).__name__}))
        sys.exit(1)
