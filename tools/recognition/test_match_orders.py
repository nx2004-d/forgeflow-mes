import base64
import io
from pathlib import Path
import tempfile
import unittest

import cv2
import numpy as np
from PIL import Image

from match_orders import features, reference_files, search


class ImageSearchTests(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.root = Path(self.folder.name)
        self.cache = self.root / 'cache'
        self.cache.mkdir()
        self.art = self.root / 'art'
        self.art.mkdir()
        self.request = dict(blackWhiteRoot=str(self.art), artworkRoot=str(self.art),
                            cacheRoot=str(self.cache), orders=[dict(workorderId=1, designNo='791021K01')], artworks=[])

    def tearDown(self):
        self.folder.cleanup()

    def test_design_number_must_be_complete_filename_token(self):
        for name in ['791021K01-final.jpg', '791021K010-unrelated.jpg']:
            Image.new('L', (32, 32)).save(self.art / name)
        entries = reference_files(self.request)
        self.assertEqual([entry['referenceName'] for entry in entries], ['791021K01-final.jpg'])

    def test_mirrored_perspective_photo_matches_and_blank_photo_does_not(self):
        rng = np.random.default_rng(123)
        drawing = np.full((650, 550), 255, np.uint8)
        for _ in range(110):
            x, y = rng.integers([25, 25], [525, 625])
            cv2.circle(drawing, (int(x), int(y)), int(rng.integers(3, 15)), 0, 2)
        Image.fromarray(drawing).save(self.art / '791021K01-final.jpg')
        matrix = cv2.getPerspectiveTransform(np.float32([[0, 0], [549, 0], [549, 649], [0, 649]]),
                                             np.float32([[60, 40], [520, 65], [510, 620], [40, 590]]))
        photo = cv2.flip(cv2.warpPerspective(drawing, matrix, (550, 650), borderValue=255), 1)
        buffer = io.BytesIO()
        Image.fromarray(photo).save(buffer, format='JPEG')
        self.request['image'] = base64.b64encode(buffer.getvalue()).decode()
        result = search(self.request)
        self.assertEqual(result['matches'][0]['workorderId'], 1)
        self.assertTrue(result['matches'][0]['mirrored'])
        self.assertGreaterEqual(result['matches'][0]['inliers'], 12)
        buffer = io.BytesIO()
        Image.new('L', (550, 650), 'white').save(buffer, format='PNG')
        self.request['image'] = base64.b64encode(buffer.getvalue()).decode()
        self.assertEqual(search(self.request)['matches'], [])

    def test_replaced_artwork_invalidates_cached_descriptors(self):
        path = self.art / '791021K01-final.png'
        Image.fromarray(np.random.default_rng(11).integers(0, 256, (180, 180), dtype=np.uint8)).save(path)
        _, before = features(path, self.cache)
        Image.new('L', (180, 180), 'white').save(path)
        _, after = features(path, self.cache)
        self.assertGreater(len(before), 0)
        self.assertEqual(len(after), 0)
        self.assertEqual(len(list(self.cache.glob('*.npz'))), 2)

    def test_silhouette_retrieval_ignores_textured_photo_background(self):
        shape = np.int32([[80, 30], [120, 35], [145, 100], [200, 145], [180, 205],
                          [150, 210], [170, 290], [110, 325], [60, 295], [75, 215],
                          [30, 190], [45, 130], [75, 90]])
        reference = np.full((400, 280), 255, np.uint8)
        cv2.fillPoly(reference, [shape], 50)
        Image.fromarray(reference).save(self.art / '791021K01-final.png')
        photo = np.random.default_rng(42).integers(0, 65, (700, 700), dtype=np.uint8)
        photo[120:620, 200:600] = 190
        product = shape * np.int32([-1, 1]) + np.int32([500, 180])
        cv2.fillPoly(photo, [product], 65)
        buffer = io.BytesIO()
        Image.fromarray(photo).save(buffer, format='PNG')
        self.request['image'] = base64.b64encode(buffer.getvalue()).decode()
        result = search(self.request)
        self.assertEqual(result['matches'][0]['workorderId'], 1)
        self.assertGreater(result['matches'][0]['shapeScore'], .9)


if __name__ == '__main__':
    unittest.main()
