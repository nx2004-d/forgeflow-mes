"""Private local business-image index. JSON CLI; no network and no MES writes.

The caller owns the fixed config and must never accept roots/indexDir from a browser.
Search/shortlist outputs contain opaque IDs, never source paths. ``previewPath`` is
an internal server result and must be streamed through the application's auth route.
"""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from functools import partial
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import sqlite3
import stat
import sys
import tempfile
import time
import unicodedata
import warnings
import zipfile

import cv2
import numpy as np
from PIL import Image, ImageOps

VERSION = 'business-image-index-v1'
BLACK_WHITE_ARCHIVE = 'black-white'
ORDER_MIN_GEOMETRIC_INLIERS = 8
RASTER = {'.jpg', '.jpeg', '.png', '.webp', '.bmp', '.tif', '.tiff', '.gif'}
METADATA_ONLY = {'.ai', '.pdf', '.eps', '.svg'}
SUPPORTED = RASTER | METADATA_ONLY
LEGACY_ORDER_STEM = re.compile(r'WP[0-9]{8}|B[0-9]{6}|[0-9]{6}|[0-9]{8}')
SKIP_DIRS = {'__macosx', '__pycache__', '.git', 'node_modules'}
HASH_DISTANCE = np.array([[.65 * (shape / 64) + .35 * (edge / 64) for edge in range(65)]
                          for shape in range(65)], dtype=np.float64)
cv2.setNumThreads(1)


class IndexErrorSafe(Exception):
    def __init__(self, code):
        self.code = code


def bounded(value, default, minimum, maximum):
    try:
        return max(minimum, min(maximum, int(value)))
    except (TypeError, ValueError):
        return default


def normalized(value):
    return unicodedata.normalize('NFKC', str(value)).casefold().strip()


def design_tokens(name):
    text = unicodedata.normalize('NFKC', Path(name).stem).upper()
    tokens = re.findall(r'(?<![A-Z0-9])(\d{6}[A-Z]\d{2}|B\d{5}[A-Z]?)(?![A-Z0-9])', text)
    if re.fullmatch(r'[A-Z]{2,16}-\d{2,16}(?:-[A-Z0-9]{1,16})*', text):
        tokens.append(text)
    # These are filename search tokens, not authority to identify or update an order.
    return sorted(set(tokens))


def is_reparse(path):
    value = path.lstat()
    return path.is_symlink() or bool(getattr(value, 'st_file_attributes', 0) & 0x400)


@contextmanager
def writer_lock(index_dir):
    handle = open(index_dir / '.writer.lock', 'a+b')
    handle.seek(0)
    if handle.read(1) == b'':
        handle.write(b'0'); handle.flush()
    handle.seek(0)
    try:
        if os.name == 'nt':
            import msvcrt
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        handle.close()
        raise IndexErrorSafe('INDEX_BUSY_RETRY')
    try:
        yield
    finally:
        if os.name == 'nt':
            import msvcrt
            handle.seek(0); msvcrt.locking(handle.fileno(), msvcrt.LK_UNLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_UN)
        handle.close()


class BusinessImageIndex:
    def __init__(self, config):
        if not isinstance(config, dict) or not config.get('indexDir'):
            raise IndexErrorSafe('INVALID_PRIVATE_CONFIG')
        self.index_dir = Path(config['indexDir']).resolve()
        self.roots = {}
        for item in config.get('roots', []):
            if not isinstance(item, dict) or not re.fullmatch(r'[A-Za-z0-9_-]{1,48}', str(item.get('id', ''))):
                raise IndexErrorSafe('INVALID_ROOT_ID')
            root = Path(item.get('path', '')).resolve()
            if not item.get('path') or item['id'] in self.roots or root == self.index_dir:
                raise IndexErrorSafe('INVALID_ROOT_CONFIG')
            self.roots[item['id']] = root
        if not self.roots or len(self.roots) > 20:
            raise IndexErrorSafe('INVALID_ROOT_CONFIG')
        self.priority = config.get('featurePriority', list(self.roots))
        if not isinstance(self.priority, list) or any(value not in self.roots for value in self.priority):
            raise IndexErrorSafe('INVALID_FEATURE_PRIORITY')
        self.priority = list(dict.fromkeys(self.priority + list(self.roots)))
        self.max_bytes = bounded(config.get('maxFileBytes'), 50 * 1024 * 1024, 1024, 100 * 1024 * 1024)
        self.max_pixels = bounded(config.get('maxImagePixels'), 40_000_000, 1000, 80_000_000)
        self.max_black_white_jpeg_pixels = bounded(config.get('maxBlackWhiteJpegPixels'), self.max_pixels,
                                                   self.max_pixels, 80_000_000)
        self.zip_entries = bounded(config.get('maxZipEntries'), 10000, 1, 50000)
        self.zip_total = bounded(config.get('maxZipUncompressedBytes'), 1024**3, 1024, 4 * 1024**3)
        self.index_dir.mkdir(parents=True, exist_ok=True)
        self.preview_dir = self.index_dir / 'previews'
        self.preview_dir.mkdir(exist_ok=True)
        self.db = sqlite3.connect(str(self.index_dir / 'images.sqlite3'), timeout=10)
        self.db.row_factory = sqlite3.Row
        self.db.execute('PRAGMA journal_mode=WAL')
        self.db.execute('PRAGMA busy_timeout=10000')
        self.db.executescript('''
            CREATE TABLE IF NOT EXISTS roots(root_id TEXT PRIMARY KEY,path TEXT NOT NULL,available INTEGER NOT NULL,active INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS assets(
                asset_id TEXT PRIMARY KEY,root_id TEXT NOT NULL,relative_path TEXT NOT NULL,member_name TEXT,
                name TEXT NOT NULL,search_text TEXT NOT NULL,design_tokens TEXT NOT NULL,extension TEXT NOT NULL,
                mtime_ns INTEGER NOT NULL,container_size INTEGER NOT NULL,size_bytes INTEGER NOT NULL,member_crc INTEGER,
                feature_state TEXT NOT NULL,feature_version TEXT,coarse_json TEXT,feature_blob BLOB,
                width_px INTEGER,height_px INTEGER,sha256 TEXT,error_code TEXT,seen_generation TEXT,
                updated_ns INTEGER NOT NULL);
            CREATE INDEX IF NOT EXISTS assets_root_seen ON assets(root_id,seen_generation);
            CREATE INDEX IF NOT EXISTS assets_feature_state ON assets(feature_state);
            CREATE INDEX IF NOT EXISTS assets_feature_scope ON assets(root_id,feature_state,feature_version,mtime_ns);
            CREATE INDEX IF NOT EXISTS assets_scoped_search_text ON assets(root_id,search_text);
            CREATE INDEX IF NOT EXISTS assets_root_mtime ON assets(root_id,mtime_ns);
            CREATE TABLE IF NOT EXISTS asset_design_tokens(token TEXT NOT NULL,asset_id TEXT NOT NULL,PRIMARY KEY(token,asset_id)) WITHOUT ROWID;
            CREATE INDEX IF NOT EXISTS design_tokens_asset ON asset_design_tokens(asset_id);
            CREATE TABLE IF NOT EXISTS index_meta(key TEXT PRIMARY KEY,value TEXT NOT NULL);
        ''')
        stored={row['root_id']:row for row in self.db.execute('SELECT * FROM roots').fetchall()}
        current={key:(os.path.normcase(row['path']),row['available']) for key,row in stored.items() if row['active']}
        desired={key:(os.path.normcase(str(root)),int(root.is_dir() and not is_reparse(root)) if root.exists() else 0) for key,root in self.roots.items()}
        if current!=desired:
            self.db.execute('UPDATE roots SET active=0')
            for root_id,root in self.roots.items():
                previous=stored.get(root_id)
                if previous and os.path.normcase(previous['path'])!=os.path.normcase(str(root)):
                    # A root ID must not silently bind old features/filenames to a new directory.
                    self.db.execute('DELETE FROM asset_design_tokens WHERE asset_id IN (SELECT asset_id FROM assets WHERE root_id=?)',(root_id,))
                    self.db.execute('DELETE FROM assets WHERE root_id=?',(root_id,))
                self.db.execute('INSERT INTO roots VALUES(?,?,?,1) ON CONFLICT(root_id) DO UPDATE SET path=excluded.path,available=excluded.available,active=1',(root_id,str(root),desired[root_id][1]))
            self.db.commit()
        if not self.db.execute("SELECT 1 FROM index_meta WHERE key='token_index_v1'").fetchone():
            for row in self.db.execute('SELECT asset_id,name,design_tokens FROM assets').fetchall():
                tokens=design_tokens(row['name'])
                self.db.execute('UPDATE assets SET design_tokens=?,search_text=? WHERE asset_id=?',(json.dumps(tokens),normalized(row['name']+' '+' '.join(tokens)),row['asset_id']))
                self.db.executemany('INSERT OR IGNORE INTO asset_design_tokens VALUES(?,?)', [(token,row['asset_id']) for token in tokens])
            self.db.execute("INSERT OR REPLACE INTO index_meta VALUES('token_index_v1','READY')")
            self.db.commit()

    def close(self):
        self.db.close()

    def status(self):
        rows = self.db.execute('''SELECT a.feature_state,COUNT(*) AS n FROM assets a JOIN roots r USING(root_id)
                                  WHERE r.active=1 AND r.available=1 GROUP BY a.feature_state''').fetchall()
        counts = {row['feature_state']: row['n'] for row in rows}
        roots = [{'id': row['root_id'], 'available': bool(row['available'])} for row in self.db.execute('SELECT * FROM roots WHERE active=1 ORDER BY root_id')]
        last = self.db.execute("SELECT value FROM index_meta WHERE key='last_refresh'").fetchone()
        return {'metadataTotal': sum(counts.values()), 'featureReady': counts.get('READY', 0),
                'featurePending': counts.get('PENDING', 0), 'metadataOnly': counts.get('METADATA_ONLY', 0),
                'featureFailed': counts.get('ERROR', 0), 'roots': roots, 'lastRefresh': json.loads(last['value']) if last else None}

    def _walk(self, root, scan_errors):
        def onerror(error):
            scan_errors.append(1)
        for base, dirs, names in os.walk(root, followlinks=False,onerror=onerror):
            kept = []
            for name in sorted(dirs):
                path = Path(base) / name
                try:
                    if name.casefold() in SKIP_DIRS or is_reparse(path) or path.resolve().is_relative_to(self.index_dir):
                        continue
                except OSError:
                    scan_errors.append(1)
                    continue
                kept.append(name)
            dirs[:] = kept
            for name in sorted(names):
                if name.startswith('._') or name == '.DS_Store':
                    continue
                path = Path(base) / name
                try:
                    if not is_reparse(path) and path.is_file() and path.resolve().is_relative_to(root) and not path.resolve().is_relative_to(self.index_dir):
                        yield path
                except OSError:
                    scan_errors.append(1)
                    continue

    def _entries(self, root_id, root, path, metrics):
        extension = path.suffix.casefold()
        if extension not in SUPPORTED and extension != '.zip':
            return
        info = path.stat()
        relative = path.relative_to(root).as_posix()
        if extension != '.zip':
            yield (root_id, relative, None, path.name, extension, info.st_mtime_ns, info.st_size, info.st_size, None)
            return
        try:
            with zipfile.ZipFile(path) as archive:
                members = archive.infolist()
                if len(members) > self.zip_entries or sum(item.file_size for item in members) > self.zip_total:
                    metrics['zipPolicySkipped'] += 1
                    return
                for member in members:
                    if member.is_dir():
                        continue
                    normalized_member = member.filename.replace('\\', '/')
                    parts = PurePosixPath(normalized_member)
                    if parts.is_absolute() or '..' in parts.parts or ':' in normalized_member or not parts.name:
                        metrics['unsafeZipMembersSkipped'] += 1
                        continue
                    if any(part.casefold() == '__macosx' or part.startswith('._') for part in parts.parts):
                        continue
                    if stat.S_ISLNK((member.external_attr >> 16) & 0xFFFF):
                        metrics['unsafeZipMembersSkipped'] += 1
                        continue
                    ext = Path(parts.name).suffix.casefold()
                    if ext not in SUPPORTED:
                        continue
                    if member.flag_bits & 1 or member.file_size > self.max_bytes or (member.compress_size > 0 and member.file_size / member.compress_size > 500):
                        metrics['zipPolicySkipped'] += 1
                        continue
                    yield (root_id, relative, member.filename, parts.name, ext, info.st_mtime_ns, info.st_size, member.file_size, member.CRC)
        except (OSError, zipfile.BadZipFile, ValueError):
            metrics['unreadableArchives'] += 1

    def refresh(self, request):
        started = time.monotonic()
        generation = str(time.time_ns())
        metrics = {'scanned': 0, 'added': 0, 'changed': 0, 'unchanged': 0, 'deleted': 0,
                   'unreadableArchives': 0, 'unsafeZipMembersSkipped': 0, 'zipPolicySkipped': 0,
                   'scanErrors':0,
                   'completeRoots': [], 'unavailableRoots': [], 'incompleteRoots': []}
        budget = bounded(request.get('maxSeconds'), 90, 1, 600)
        with writer_lock(self.index_dir):
            for root_id, root in self.roots.items():
                if not root.is_dir() or is_reparse(root):
                    self.db.execute('UPDATE roots SET available=0 WHERE root_id=?',(root_id,))
                    self.db.commit()
                    metrics['unavailableRoots'].append(root_id)
                    continue
                self.db.execute('UPDATE roots SET available=1 WHERE root_id=?',(root_id,))
                complete = True
                scan_errors=[]
                archive_errors_before=metrics['unreadableArchives']
                for path in self._walk(root,scan_errors):
                    if time.monotonic() - started >= budget:
                        complete = False
                        break
                    for values in self._entries(root_id, root, path, metrics):
                        rid, relative, member, name, ext, mtime, container_size, size, crc = values
                        identity = json.dumps([rid, relative, member], ensure_ascii=False, separators=(',', ':'))
                        asset_id = hashlib.sha256(identity.encode('utf-8')).hexdigest()
                        old = self.db.execute('SELECT mtime_ns,container_size,size_bytes,member_crc FROM assets WHERE asset_id=?', (asset_id,)).fetchone()
                        metrics['scanned'] += 1
                        unchanged = old and (old['mtime_ns'], old['container_size'], old['size_bytes'], old['member_crc']) == (mtime, container_size, size, crc)
                        if unchanged:
                            self.db.execute('UPDATE assets SET seen_generation=? WHERE asset_id=?', (generation, asset_id))
                            metrics['unchanged'] += 1
                            if metrics['scanned']%500==0:self.db.commit()
                            continue
                        tokens = design_tokens(name)
                        state = 'PENDING' if ext in RASTER else 'METADATA_ONLY'
                        self.db.execute('''INSERT INTO assets(asset_id,root_id,relative_path,member_name,name,search_text,design_tokens,extension,mtime_ns,container_size,size_bytes,member_crc,feature_state,seen_generation,updated_ns)
                            VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(asset_id) DO UPDATE SET
                            name=excluded.name,search_text=excluded.search_text,design_tokens=excluded.design_tokens,
                            extension=excluded.extension,mtime_ns=excluded.mtime_ns,container_size=excluded.container_size,
                            size_bytes=excluded.size_bytes,member_crc=excluded.member_crc,feature_state=excluded.feature_state,
                            feature_version=NULL,coarse_json=NULL,feature_blob=NULL,width_px=NULL,height_px=NULL,sha256=NULL,error_code=NULL,
                            seen_generation=excluded.seen_generation,updated_ns=excluded.updated_ns''',
                            (asset_id, rid, relative, member, name, normalized(name + ' ' + ' '.join(tokens)), json.dumps(tokens), ext, mtime, container_size, size, crc, state, generation, time.time_ns()))
                        self.db.execute('DELETE FROM asset_design_tokens WHERE asset_id=?', (asset_id,))
                        self.db.executemany('INSERT INTO asset_design_tokens VALUES(?,?)', [(token,asset_id) for token in tokens])
                        metrics['changed' if old else 'added'] += 1
                        if metrics['scanned'] % 500 == 0:
                            self.db.commit()
                metrics['scanErrors']+=len(scan_errors)
                if scan_errors or metrics['unreadableArchives']>archive_errors_before:
                    complete=False
                if complete:
                    deleted = self.db.execute('SELECT asset_id FROM assets WHERE root_id=? AND seen_generation<>?', (root_id, generation)).fetchall()
                    self.db.execute('DELETE FROM assets WHERE root_id=? AND seen_generation<>?', (root_id, generation))
                    self.db.execute('DELETE FROM asset_design_tokens WHERE asset_id NOT IN (SELECT asset_id FROM assets)')
                    metrics['deleted'] += len(deleted)
                    for row in deleted:
                        (self.preview_dir / (row['asset_id'] + '.jpg')).unlink(missing_ok=True)
                    metrics['completeRoots'].append(root_id)
                else:
                    metrics['incompleteRoots'].append(root_id)
                self.db.commit()
            metrics['elapsedMs'] = round((time.monotonic() - started) * 1000)
            metrics['complete'] = not metrics['incompleteRoots'] and not metrics['unavailableRoots']
            self.db.execute("INSERT INTO index_meta VALUES('last_refresh',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", (json.dumps(metrics),))
            self.db.commit()
        return dict(metrics, status=self.status())

    def _row(self, asset_id):
        if not re.fullmatch(r'[a-f0-9]{64}', str(asset_id)):
            raise IndexErrorSafe('INVALID_ASSET_ID')
        row = self.db.execute('''SELECT a.* FROM assets a JOIN roots r USING(root_id)
                                 WHERE a.asset_id=? AND r.active=1 AND r.available=1''', (asset_id,)).fetchone()
        if not row:
            raise IndexErrorSafe('ASSET_NOT_FOUND')
        return row

    def _payload(self, row):
        root = self.roots[row['root_id']]
        path = root / row['relative_path']
        try:
            if not path.resolve(strict=True).is_relative_to(root) or is_reparse(path):
                raise IndexErrorSafe('SOURCE_OUTSIDE_WHITELIST')
            # Reject reparse points anywhere in the relative path, not just its leaf.
            parent = path.parent
            while parent != root:
                if is_reparse(parent):
                    raise IndexErrorSafe('SOURCE_OUTSIDE_WHITELIST')
                parent = parent.parent
            info = path.stat()
            if (info.st_mtime_ns, info.st_size) != (row['mtime_ns'], row['container_size']):
                raise IndexErrorSafe('SOURCE_CHANGED_REFRESH_REQUIRED')
            if row['size_bytes'] > self.max_bytes:
                raise IndexErrorSafe('IMAGE_FILE_TOO_LARGE')
            if row['member_name']:
                with zipfile.ZipFile(path) as archive:
                    member = archive.getinfo(row['member_name'])
                    if member.CRC != row['member_crc'] or member.file_size != row['size_bytes']:
                        raise IndexErrorSafe('SOURCE_CHANGED_REFRESH_REQUIRED')
                    data = archive.read(member)
            else:
                data = path.read_bytes()
            if len(data) > self.max_bytes:
                raise IndexErrorSafe('IMAGE_FILE_TOO_LARGE')
            if row['sha256'] and hashlib.sha256(data).hexdigest() != row['sha256']:
                raise IndexErrorSafe('SOURCE_CHANGED_REFRESH_REQUIRED')
            return data
        except IndexErrorSafe:
            raise
        except (OSError, KeyError, zipfile.BadZipFile):
            raise IndexErrorSafe('SOURCE_UNREADABLE')

    def _image(self, data, side=640, *, black_white_reference=False):
        try:
            with warnings.catch_warnings():
                warnings.simplefilter('error', Image.DecompressionBombWarning)
                with Image.open(io.BytesIO(data)) as source:
                    width, height = source.size
                    if source.format not in {'JPEG', 'MPO', 'PNG', 'WEBP', 'BMP', 'TIFF', 'GIF'}:
                        raise IndexErrorSafe('NOT_A_SUPPORTED_RASTER')
                    reference_jpeg = black_white_reference and source.format in {'JPEG', 'MPO'}
                    pixel_limit = self.max_black_white_jpeg_pixels if reference_jpeg else self.max_pixels
                    if width * height > pixel_limit or width < 1 or height < 1:
                        raise IndexErrorSafe('IMAGE_PIXEL_LIMIT')
                    source.seek(0)
                    if width * height > self.max_pixels:
                        # Ask the JPEG decoder to downsample before allocating the raster.
                        ratio = min(side / max(width, height), .5, (self.max_pixels / (width * height)) ** .5 / 2)
                        source.draft('RGB', (max(1, int(width * ratio)), max(1, int(height * ratio))))
                        if source.width * source.height > self.max_pixels:
                            raise IndexErrorSafe('IMAGE_PIXEL_LIMIT')
                    else:
                        source.draft('RGB', (side, side))
                    image = ImageOps.exif_transpose(source).convert('RGB')
                    image.thumbnail((side, side))
                    return image.copy(), width, height
        except (Image.DecompressionBombWarning,Image.DecompressionBombError):
            raise IndexErrorSafe('IMAGE_PIXEL_LIMIT')

    @staticmethod
    def _hash_view(gray):
        small = cv2.resize(gray, (32, 32), interpolation=cv2.INTER_AREA).astype(np.float32)
        dct = cv2.dct(small)[:8, :8].reshape(-1)
        median = float(np.median(dct[1:]))
        value = 0
        for bit in dct > median:
            value = (value << 1) | int(bit)
        edges = cv2.Canny(gray, 60, 160)
        tile = cv2.resize(edges, (9, 8), interpolation=cv2.INTER_AREA)
        edge_hash = 0
        for bit in (tile[:, 1:] > tile[:, :-1]).reshape(-1):
            edge_hash = (edge_hash << 1) | int(bit)
        return [format(value, '016x'), format(edge_hash, '016x')]

    @classmethod
    def _coarse(cls, gray, orientations=False):
        height, width = gray.shape
        views = [gray]
        if min(height, width) >= 64:
            views += [gray[height//8:height*7//8, width//8:width*7//8],
                      gray[:, :width//2], gray[:, width//2:], gray[:height//2], gray[height//2:]]
        hashes = []
        for view in views:
            variants = [view]
            if orientations:
                variants = [np.rot90(view, turn).copy() for turn in range(4)]
                variants += [cv2.flip(item, 1) for item in list(variants)]
            hashes.extend(cls._hash_view(item) for item in variants)
        return hashes

    @staticmethod
    def _orb(gray):
        keys, descriptors = cv2.ORB_create(nfeatures=500, fastThreshold=12).detectAndCompute(gray, None)
        points = np.float32([key.pt for key in keys]).reshape(-1, 2)
        if descriptors is None:
            descriptors = np.empty((0, 32), np.uint8)
        return points, descriptors

    def features(self, request):
        started = time.monotonic()
        limit = bounded(request.get('limit'), 100, 1, 1000)
        budget = bounded(request.get('maxSeconds'), 20, 1, 120)
        done = failed = changed = 0
        with writer_lock(self.index_dir):
            retried=0
            if request.get('retryErrors') is True:
                retried=self.db.execute("UPDATE assets SET feature_state='PENDING',error_code=NULL WHERE feature_state='ERROR' AND root_id IN (SELECT root_id FROM roots WHERE active=1 AND available=1)").rowcount
                self.db.commit()
            order='CASE a.root_id '+ ' '.join('WHEN ? THEN '+str(rank) for rank,_ in enumerate(self.priority))+' ELSE 99 END'
            rows = self.db.execute('''SELECT a.* FROM assets a JOIN roots r USING(root_id)
                WHERE r.active=1 AND r.available=1 AND a.feature_state='PENDING' ORDER BY '''+order+',a.mtime_ns DESC,a.asset_id LIMIT ?', self.priority+[limit]).fetchall()
            for row in rows:
                if time.monotonic() - started >= budget:
                    break
                try:
                    data = self._payload(row)
                    image, width, height = self._image(data, black_white_reference=row['root_id'] == BLACK_WHITE_ARCHIVE)
                    gray = cv2.cvtColor(np.asarray(image), cv2.COLOR_RGB2GRAY)
                    coarse = self._coarse(gray)
                    points, descriptors = self._orb(gray)
                    blob = io.BytesIO(); np.savez_compressed(blob, points=points, descriptors=descriptors)
                    self.db.execute('''UPDATE assets SET feature_state='READY',feature_version=?,coarse_json=?,feature_blob=?,width_px=?,height_px=?,sha256=?,error_code=NULL WHERE asset_id=?''',
                        (VERSION, json.dumps(coarse), blob.getvalue(), width, height, hashlib.sha256(data).hexdigest(), row['asset_id']))
                    done += 1
                except IndexErrorSafe as error:
                    code = error.code
                    if code == 'SOURCE_CHANGED_REFRESH_REQUIRED':
                        changed += 1
                    self.db.execute("UPDATE assets SET feature_state='ERROR',error_code=? WHERE asset_id=?", (code, row['asset_id']))
                    failed += 1
                except (OSError, ValueError, cv2.error, Image.DecompressionBombWarning, Image.DecompressionBombError):
                    self.db.execute("UPDATE assets SET feature_state='ERROR',error_code='RASTER_DECODE_FAILED' WHERE asset_id=?", (row['asset_id'],))
                    failed += 1
                self.db.commit()
        return {'processed': done, 'failed': failed, 'sourcesChanged': changed,'retriedErrors':retried, 'elapsedMs': round((time.monotonic()-started)*1000), 'status': self.status()}

    @staticmethod
    def _design_numbers(row):
        tokens = json.loads(row['design_tokens'])
        if row['extension'] in RASTER and row['root_id'] == BLACK_WHITE_ARCHIVE:
            stem = normalized(Path(row['name']).stem).upper()
            if LEGACY_ORDER_STEM.fullmatch(stem) and stem not in tokens:
                tokens.append(stem)
        return tokens

    @staticmethod
    def _public(row):
        return {'assetId': row['asset_id'], 'rootId': row['root_id'], 'name': row['name'],
                'designNos': BusinessImageIndex._design_numbers(row), 'raster': row['extension'] in RASTER,
                'sourceKind': 'ZIP_MEMBER' if row['member_name'] else 'FILE', 'featureState': row['feature_state'],
                'width': row['width_px'], 'height': row['height_px'], 'needsHumanReview': True}

    def search(self, request):
        query = normalized(request.get('query', ''))
        if not query or len(query) > 200:
            raise IndexErrorSafe('INVALID_SEARCH_QUERY')
        black_white_only = self._black_white_only(request)
        limit = bounded(request.get('limit'), 20, 1, 100)
        token_query=query.upper()
        exact_token=bool(re.fullmatch(r'\d{6}[A-Z]\d{2}|B\d{5}[A-Z]?|[A-Z]{2,16}-\d{2,16}(?:-[A-Z0-9]{1,16})*',token_query))
        predicate = 'r.active=1 AND r.available=1'
        parameters = []
        raster_extensions = sorted(RASTER)
        raster_slots = ','.join('?' for _ in raster_extensions)
        if black_white_only:
            predicate += f' AND a.root_id=? AND a.extension IN ({raster_slots})'
            parameters.extend([BLACK_WHITE_ARCHIVE, *raster_extensions])
        if exact_token:
            predicate += ' AND a.asset_id IN (SELECT asset_id FROM asset_design_tokens WHERE token=?)'
            parameters.append(token_query)
        elif black_white_only and LEGACY_ORDER_STEM.fullmatch(token_query):
            # Existing index rows contain the normalized name even without a legacy design token.
            predicate += f' AND a.search_text IN ({raster_slots})'
            parameters.extend(query + extension for extension in raster_extensions)
        else:
            escaped = query.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_')
            predicate += " AND a.search_text LIKE ? ESCAPE '\\'"
            parameters.append('%'+escaped+'%')
        total = self.db.execute('SELECT COUNT(*) FROM assets a JOIN roots r USING(root_id) WHERE '+predicate, parameters).fetchone()[0]
        rows = self.db.execute('SELECT a.* FROM assets a JOIN roots r USING(root_id) WHERE '+predicate+' ORDER BY a.name,a.asset_id LIMIT ?', [*parameters, limit]).fetchall()
        return {'query': query, 'total': total, 'items': [self._public(row) for row in rows], 'usesExactTokenIndex':exact_token,'filenameTokensAreNotConfirmedOrderMatches': True}

    def lookup(self, request):
        return {'item':self._public(self._row(request.get('assetId'))), 'metadataOnly':True}

    @staticmethod
    def _score_hashes(cursor, query_hashes, order_candidates=False):
        query = np.asarray(query_hashes, dtype=np.uint64)[None, None, :, :]
        scored = []
        for rows in iter(lambda: cursor.fetchmany(256), []):
            by_view_count = {}
            for row in rows:
                if order_candidates and not BusinessImageIndex._design_numbers(row):
                    continue
                hashes = [(int(shape, 16), int(edge, 16)) for shape, edge in json.loads(row['coarse_json'])]
                by_view_count.setdefault(len(hashes), []).append((row['asset_id'], hashes))
            for group in by_view_count.values():
                references = np.asarray([hashes for _, hashes in group], dtype=np.uint64)[:, :, None, :]
                counts = np.bitwise_count(references ^ query)
                distances = HASH_DISTANCE[counts[..., 0], counts[..., 1]].min(axis=(1, 2))
                scored.extend((1.0 - float(distance), asset_id) for (asset_id, _), distance in zip(group, distances))
        return scored

    def _refine_match(self, queries, candidate):
        coarse_score, row = candidate
        best = 0
        mirrored = False
        with np.load(io.BytesIO(row['feature_blob']), allow_pickle=False) as saved:
            ref_points, ref_desc = saved['points'], saved['descriptors']
        if len(ref_desc) >= 4:
            matcher = cv2.BFMatcher(cv2.NORM_HAMMING)
            for mirror, (query_points, query_desc) in enumerate(queries):
                if len(query_desc) < 4:
                    continue
                pairs = matcher.knnMatch(ref_desc, query_desc, k=2)
                good = [pair[0] for pair in pairs if len(pair)==2 and pair[0].distance < .75*pair[1].distance]
                unique = {}
                for pair in sorted(good, key=lambda pair: pair.distance):
                    unique.setdefault(pair.trainIdx, pair)
                good = list(unique.values())
                if len(good) >= 4:
                    _, mask = cv2.findHomography(np.float32([ref_points[pair.queryIdx] for pair in good]), np.float32([query_points[pair.trainIdx] for pair in good]), cv2.RANSAC, 5.0)
                    count = int(mask.sum()) if mask is not None else 0
                    if count > best:
                        best = count
                        mirrored = bool(mirror)
        item = self._public(row)
        item.update({'rankingScore': round(coarse_score + .4*min(best/20, 1), 5), 'coarseSimilarity': round(coarse_score, 5), 'geometricInliers': best, 'mirroredFeatureView': mirrored})
        return item

    @staticmethod
    def _order_candidates(refined):
        seen_designs = set()
        selected = []
        for item in refined:
            if item['rootId'] != BLACK_WHITE_ARCHIVE or item['geometricInliers'] < ORDER_MIN_GEOMETRIC_INLIERS:
                continue
            designs = {code.upper() for code in item['designNos']}
            if not designs.difference(seen_designs):
                continue
            seen_designs.update(designs)
            selected.append(item)
        return selected

    def shortlist(self, request):
        encoded = request.get('imageBase64')
        if not isinstance(encoded, str) or len(encoded) > 14 * 1024 * 1024:
            raise IndexErrorSafe('INVALID_QUERY_IMAGE')
        try:
            data = base64.b64decode(encoded, validate=True)
        except (ValueError, TypeError):
            raise IndexErrorSafe('INVALID_QUERY_IMAGE')
        if len(data) > 10 * 1024 * 1024:
            raise IndexErrorSafe('QUERY_IMAGE_TOO_LARGE')
        recent = request.get('recent', False)
        black_white_only = self._black_white_only(request)
        order_candidates = request.get('orderCandidates', False)
        if not isinstance(order_candidates, bool):
            raise IndexErrorSafe('INVALID_ORDER_CANDIDATE_SCOPE')
        if order_candidates:
            black_white_only = True
        if not isinstance(recent, bool):
            raise IndexErrorSafe('INVALID_RECENT_SCOPE')
        now_ns = time.time_ns()
        cutoff_ns = now_ns - 10 * 24 * 60 * 60 * 1_000_000_000
        scope_mode = 'ALL_INDEXED_BLACK_WHITE' if black_white_only else 'ALL_INDEXED'
        scope = {'mode': 'RECENT_10_DAYS_BLACK_WHITE' if recent else scope_mode,
                 'timeBasis': 'FILE_OR_ZIP_MTIME' if recent else None,
                 'fromMtimeNs': cutoff_ns if recent else None, 'toMtimeNs': now_ns if recent else None}
        image, _, _ = self._image(data)
        gray = cv2.cvtColor(np.asarray(image), cv2.COLOR_RGB2GRAY)
        query_hashes = [[int(a, 16), int(b, 16)] for a, b in self._coarse(gray, orientations=True)]
        queries = [self._orb(gray), self._orb(cv2.flip(gray, 1))]
        status = self.status()
        if float(gray.std()) < 3 or max(len(desc) for _, desc in queries) < 4:
            return {'items': [], 'queryInformative': False, 'reason': 'QUERY_TOO_LITTLE_PATTERN_DETAIL', 'coverage': status, 'scope': scope, 'notExhaustive': True}
        started = time.monotonic()
        fields = 'a.asset_id,a.coarse_json'
        if order_candidates:
            fields += ',a.design_tokens,a.name,a.extension,a.root_id'
        sql = f'''SELECT {fields} FROM assets a JOIN roots r USING(root_id)
             WHERE r.active=1 AND r.available=1 AND a.feature_state='READY' AND a.feature_version=?'''
        args = [VERSION]
        if recent or black_white_only:
            sql += ' AND a.root_id=?'
            args.append(BLACK_WHITE_ARCHIVE)
        if recent:
            sql += ' AND a.mtime_ns>=? AND a.mtime_ns<=?'
            args.extend([cutoff_ns, now_ns])
        with self.db:
            # Use one WAL snapshot for scores and features, then release it before ORB.
            self.db.execute('BEGIN')
            candidates = self._score_hashes(self.db.execute(sql, args), query_hashes, order_candidates)
            candidates.sort(key=lambda item: (-item[0], item[1]))
            shortlist = candidates[:bounded(request.get('refineLimit'), 120, 1, 300)]
            feature_rows = {}
            if shortlist:
                ids = [asset_id for _, asset_id in shortlist]
                slots = ','.join('?' for _ in ids)
                feature_rows = {row['asset_id']: row for row in self.db.execute(
                    f'SELECT * FROM assets WHERE asset_id IN ({slots})', ids)}
        work = [(score, feature_rows[asset_id]) for score, asset_id in shortlist]
        refine = partial(self._refine_match, queries)
        # The server admits up to three index workers at once. Cap each calculator's threads.
        threads = min(4, max(1, (os.cpu_count() or 1) // 3), len(work))
        if threads <= 1:
            refined = [refine(candidate) for candidate in work]
        else:
            with ThreadPoolExecutor(max_workers=threads) as pool:
                refined = list(pool.map(refine, work))
        refined.sort(key=lambda item: (-item['rankingScore'], item['assetId']))
        if order_candidates:
            refined = self._order_candidates(refined)
        return {'items': refined[:bounded(request.get('limit'), 12, 1, 50)], 'queryInformative': True,
                'method': 'LOCAL_MULTIVIEW_HASH_ORB_RANSAC_SHORTLIST', 'featureAssetsCompared': len(candidates),
                'orbRefinements': len(shortlist), 'coverage': status, 'scope': scope, 'notExhaustive': True,
                'scoreIsNotProbabilityOrAccuracy': True, 'elapsedMs': round((time.monotonic()-started)*1000)}

    @staticmethod
    def _black_white_only(request):
        flag = request.get('blackWhiteOnly', False)
        if not isinstance(flag, bool):
            raise IndexErrorSafe('INVALID_BLACK_WHITE_SCOPE')
        return flag

    def preview(self, request):
        row = self._row(request.get('assetId'))
        if row['extension'] not in RASTER:
            raise IndexErrorSafe('METADATA_ONLY_SOURCE_NO_PREVIEW')
        data = self._payload(row)
        image, _, _ = self._image(data, side=1600, black_white_reference=row['root_id'] == BLACK_WHITE_ARCHIVE)
        target = self.preview_dir / (row['asset_id'] + '.jpg')
        descriptor,name=tempfile.mkstemp(prefix=row['asset_id']+'-',suffix='.tmp',dir=self.preview_dir)
        os.close(descriptor);temporary=Path(name)
        try:
            image.save(temporary, format='JPEG', quality=88)
            os.replace(temporary, target)
        finally:temporary.unlink(missing_ok=True)
        return {'assetId': row['asset_id'], 'previewPath': str(target), 'mimeType': 'image/jpeg', 'internalServerResultOnly': True}

    def handle(self, request):
        if not isinstance(request, dict) or any(key in request for key in ['roots', 'indexDir', 'path', 'sourcePath']):
            raise IndexErrorSafe('CLIENT_PATHS_NOT_ALLOWED')
        action = request.get('action', 'status')
        handlers = {'status': lambda _: self.status(), 'refresh': self.refresh, 'features': self.features,
                    'search': self.search, 'lookup':self.lookup,'shortlist': self.shortlist, 'preview': self.preview}
        if action not in handlers:
            raise IndexErrorSafe('UNKNOWN_ACTION')
        return dict(handlers[action](request), ok=True, action=action, indexVersion=VERSION,
                    automaticWorkflowAuthorization=False, localOnly=True)


def main():
    # Java consumes UTF-8 JSON even when Windows' inherited pipe encoding is legacy.
    if hasattr(sys.stdout, 'reconfigure'):
        sys.stdout.reconfigure(encoding='utf-8', errors='strict')
    parser = argparse.ArgumentParser(description='Private business image index JSON CLI')
    parser.add_argument('--config', required=True)
    args = parser.parse_args()
    index = None
    try:
        config = json.loads(Path(args.config).read_text(encoding='utf-8-sig'))
        raw = sys.stdin.buffer.read(16 * 1024 * 1024 + 1)
        if len(raw) > 16 * 1024 * 1024:
            raise IndexErrorSafe('REQUEST_TOO_LARGE')
        request = json.loads(raw.decode('utf-8-sig')) if raw.strip() else {'action': 'status'}
        index = BusinessImageIndex(config)
        result = index.handle(request)
    except IndexErrorSafe as error:
        result = {'ok': False, 'error': error.code, 'automaticWorkflowAuthorization': False, 'localOnly': True}
    except (ValueError, OSError, sqlite3.Error, cv2.error, Image.DecompressionBombWarning, Image.DecompressionBombError):
        result = {'ok': False, 'error': 'INDEX_IO_OR_IMAGE_ERROR', 'automaticWorkflowAuthorization': False, 'localOnly': True}
    except Exception:
        # Never emit private paths or decoder details through a service response.
        result = {'ok': False, 'error': 'INDEX_INTERNAL_ERROR', 'automaticWorkflowAuthorization': False, 'localOnly': True}
    finally:
        if index:
            index.close()
    print(json.dumps(result, ensure_ascii=False, separators=(',', ':')))
    return 0 if result.get('ok') else 2


if __name__ == '__main__':
    raise SystemExit(main())
