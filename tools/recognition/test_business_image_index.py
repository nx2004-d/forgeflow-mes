"""Meaningful isolated safety/incremental/portable tests; no business DB or model calls."""
import base64
import io
import json
import os
from pathlib import Path
import tempfile
import subprocess
import sys
import time
import unittest
from unittest import mock
import zipfile

import cv2
import numpy as np
from PIL import Image

from business_image_index import BusinessImageIndex, IndexErrorSafe, writer_lock


def raster(seed=3):
    rng = np.random.default_rng(seed)
    image = np.full((360, 360, 3), 255, np.uint8)
    for _ in range(30):
        x, y = rng.integers(20, 320, 2)
        cv2.circle(image, (int(x), int(y)), int(rng.integers(4, 19)), (0, 0, 0), 2)
    cv2.putText(image, 'PIN '+str(seed), (40, 180), cv2.FONT_HERSHEY_SIMPLEX, 1.5, (0, 0, 0), 2)
    success, data = cv2.imencode('.png', image)
    assert success
    return data.tobytes()


class BusinessIndexTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.base = Path(self.temporary.name)
        self.root = self.base/'business'
        self.root.mkdir()
        self.index = BusinessImageIndex({'indexDir': str(self.base/'private-index'), 'roots': [{'id': 'black-white', 'path': str(self.root)}]})

    def tearDown(self):
        self.index.close()
        self.temporary.cleanup()

    def request(self, action, **kwargs):
        return self.index.handle(dict(action=action, **kwargs))

    def test_names_tokens_metadata_and_paths_are_private(self):
        (self.root/'791017K02-Synthetic Artwork.png').write_bytes(raster())
        (self.root/'ABC-123.ai').write_bytes(b'not executed or rendered')
        (self.root/'skip.exe').write_bytes(b'not indexed')
        result=self.request('refresh')
        self.assertEqual(result['added'], 2)
        search=self.request('search', query='791017K02')
        self.assertEqual(search['items'][0]['designNos'], ['791017K02'])
        self.assertRegex(search['items'][0]['assetId'], r'^[a-f0-9]{64}$')
        lookup=self.request('lookup',assetId=search['items'][0]['assetId'])
        self.assertEqual(lookup['item']['designNos'],['791017K02'])
        self.assertNotIn(str(self.root),json.dumps(lookup))
        self.assertNotIn(str(self.root), json.dumps(search))
        self.assertNotIn('relative_path', json.dumps(search))
        self.assertEqual(self.request('search', query='ABC-123')['items'][0]['featureState'], 'METADATA_ONLY')
        self.assertFalse(result['automaticWorkflowAuthorization'])

    def test_zip_member_safety_no_extraction_and_preview(self):
        with zipfile.ZipFile(self.root/'source.zip','w') as archive:
            archive.writestr('images/791012V01.png', raster())
            archive.writestr('../escape.png', raster())
            archive.writestr('/absolute.png', raster())
            archive.writestr('__MACOSX/ignored.png', raster())
            archive.writestr('images/doc.pdf', b'%PDF-placeholder')
        result=self.request('refresh')
        self.assertEqual(result['added'], 2)
        self.assertEqual(result['unsafeZipMembersSkipped'], 2)
        self.assertFalse((self.base/'escape.png').exists())
        item=self.request('search', query='791012V01')['items'][0]
        self.assertEqual(item['sourceKind'], 'ZIP_MEMBER')
        preview=self.request('preview', assetId=item['assetId'])
        path=Path(preview['previewPath'])
        self.assertTrue(path.is_relative_to(self.base/'private-index'))
        with Image.open(path) as image:
            self.assertEqual(image.format, 'JPEG')

    def test_incremental_change_invalidates_features_and_deletion_prunes(self):
        source=self.root/'790901N01.png';source.write_bytes(raster())
        self.request('refresh');self.assertEqual(self.request('features')['processed'],1)
        self.assertEqual(self.request('refresh')['changed'],0)
        source.write_bytes(raster(9))
        now=time.time_ns()+1_000_000;os.utime(source,ns=(now,now))
        self.assertEqual(self.request('refresh')['changed'],1)
        self.assertEqual(self.request('status')['featurePending'],1)
        self.request('features');source.unlink()
        self.assertEqual(self.request('refresh')['deleted'],1)
        self.assertEqual(self.request('search',query='790901N01')['total'],0)

    def test_changed_source_is_not_silently_read(self):
        source=self.root/'791102N01.png';source.write_bytes(raster())
        self.request('refresh')
        item=self.request('search',query='791102N01')['items'][0]
        source.write_bytes(b'changed source')
        with self.assertRaises(IndexErrorSafe) as error:
            self.request('preview',assetId=item['assetId'])
        self.assertEqual(error.exception.code,'SOURCE_CHANGED_REFRESH_REQUIRED')

    def test_shortlist_is_auxiliary_with_real_geometry_and_partial_coverage(self):
        (self.root/'791012V01.png').write_bytes(raster(3))
        (self.root/'790901N01.png').write_bytes(raster(31))
        (self.root/'pending.png').write_bytes(raster(88))
        self.request('refresh');self.request('features',limit=2)
        # Feature order is opaque-ID order, so process the remaining one too.
        self.request('features')
        result=self.request('shortlist',imageBase64=base64.b64encode(raster(3)).decode())
        self.assertEqual(result['items'][0]['name'],'791012V01.png')
        self.assertGreater(result['items'][0]['geometricInliers'],3)
        self.assertTrue(result['items'][0]['needsHumanReview'])
        self.assertTrue(result['notExhaustive'])
        self.assertTrue(result['scoreIsNotProbabilityOrAccuracy'])
        self.assertFalse(result['automaticWorkflowAuthorization'])
        (self.root/'unprocessed.png').write_bytes(raster(123));self.request('refresh')
        partial=self.request('shortlist',imageBase64=base64.b64encode(raster(3)).decode())
        self.assertEqual(partial['coverage']['featurePending'],1)

    def test_batch_hash_scoring_equals_the_scalar_formula_for_all_view_counts(self):
        high = (1 << 64) - 1
        query = [(0, high), (high, 0), (1 << 63, 123)]
        references = {'one': [(0, high)],
                      'six': [(80, 720), (high, high), (750, 25), (1 << 63, 33), (0, 0), (94, 20)],
                      'tie': [(high, 0)]}
        rows = [{'asset_id': asset_id, 'coarse_json': json.dumps([(hex(a), hex(b)) for a, b in views])}
                for asset_id, views in references.items()]
        cursor = mock.Mock()
        cursor.fetchmany.side_effect = [rows[:2], rows[2:], []]
        actual = {asset_id: score for score, asset_id in self.index._score_hashes(cursor, query)}
        expected = {asset_id: 1.0 - min(.65*((a ^ c).bit_count()/64) + .35*((b ^ d).bit_count()/64)
                                        for a, b in query for c, d in views)
                    for asset_id, views in references.items()}
        self.assertEqual(actual, expected)

    def test_order_candidates_filter_and_group_before_limiting_results(self):
        files = ['791012V01-a.png', '791012V01-b.png', '791012V02.png', 'no-code.png', '791012V03.png']
        for i, name in enumerate(files):
            (self.root / name).write_bytes(raster(i + 3))
        self.request('refresh')
        self.request('features')
        scores = dict(zip(files, [(1.3, 12), (1.2, 16), (1.1, 7), (1.0, 15), (.9, 8)]))

        def refine(_queries, candidate):
            item = self.index._public(candidate[1])
            item['rankingScore'], item['geometricInliers'] = scores[item['name']]
            return item

        params = {'imageBase64': base64.b64encode(raster()).decode(), 'limit': 2}
        with mock.patch.object(self.index, '_refine_match', side_effect=refine):
            generic = self.request('shortlist', **params)
            orders = self.request('shortlist', **params, orderCandidates=True)
        self.assertEqual([r['name'] for r in generic['items']], files[:2])
        self.assertEqual([r['name'] for r in orders['items']], [files[0], files[-1]])
        self.assertEqual(orders['featureAssetsCompared'], len(files) - 1)
        self.assertFalse(orders['automaticWorkflowAuthorization'])
        with self.assertRaises(IndexErrorSafe) as error:
            self.request('shortlist', **params, orderCandidates='true')
        self.assertEqual(error.exception.code, 'INVALID_ORDER_CANDIDATE_SCOPE')

    def test_recent_shortlist_filters_before_ranking_and_keeps_default_scope(self):
        other = self.base/'other'
        other.mkdir()
        old = self.root/'old.png'
        recent = self.root/'recent.png'
        future = self.root/'future.png'
        elsewhere = other/'other.png'
        for file in (old, recent, future, elsewhere):
            file.write_bytes(raster(3))
        now = time.time_ns()
        day = 24*60*60*1_000_000_000
        for file, stamp in [(old, now-11*day), (recent, now-5*day), (future, now+day), (elsewhere, now-day)]:
            os.utime(file, ns=(stamp, stamp))
        second = BusinessImageIndex({'indexDir': str(self.base/'scoped-index'), 'roots': [
            {'id':'black-white', 'path':str(self.root)}, {'id':'other', 'path':str(other)}]})
        try:
            second.handle({'action':'refresh'})
            second.handle({'action':'features'})
            payload = base64.b64encode(raster(3)).decode()
            with mock.patch('business_image_index.time.time_ns', return_value=now):
                result = second.handle({'action':'shortlist', 'imageBase64':payload, 'recent':True})
                self.assertEqual([item['name'] for item in result['items']], ['recent.png'])
                self.assertEqual(result['featureAssetsCompared'],1)
                self.assertEqual(result['scope']['timeBasis'],'FILE_OR_ZIP_MTIME')
                self.assertEqual(result['scope']['fromMtimeNs'],now-10*day)
                self.assertTrue(result['notExhaustive'])
                full = second.handle({'action':'shortlist', 'imageBase64':payload})
                self.assertEqual(full['featureAssetsCompared'],4)
                self.assertEqual(full['scope']['mode'],'ALL_INDEXED')
                with self.assertRaises(IndexErrorSafe):
                    second.handle({'action':'shortlist', 'imageBase64':payload, 'recent':'true'})
        finally:
            second.close()

    def test_black_white_archive_filters_before_the_candidate_limits(self):
        elsewhere = self.base / 'other'
        elsewhere.mkdir()
        data = raster(3)
        for number in range(15):
            (elsewhere / f'{number}.png').write_bytes(data)
        # Change all four corners, leaving enough common points for a visual match.
        adjusted = cv2.imdecode(np.frombuffer(data, dtype=np.uint8), cv2.IMREAD_COLOR)
        for x, y in [(42, 42), (318, 42), (42, 318), (318, 318)]:
            cv2.circle(adjusted, (x, y), 36, (0, 0, 0), -1)
        (self.root / '791012V01.png').write_bytes(cv2.imencode('.png', adjusted)[1].tobytes())
        index = BusinessImageIndex({'indexDir': str(self.base / 'scoped-index'), 'roots': [
            {'id': 'black-white', 'path': str(self.root)}, {'id': 'other', 'path': str(elsewhere)}]})
        try:
            index.handle({'action': 'refresh'})
            index.handle({'action': 'features'})
            request = {'action': 'shortlist', 'imageBase64': base64.b64encode(data).decode(),
                       'refineLimit': 12}
            unscoped = index.handle(request)
            self.assertEqual(unscoped['featureAssetsCompared'], 16)
            self.assertTrue(all(item['rootId'] == 'other' for item in unscoped['items']))

            scoped = index.handle({**request, 'blackWhiteOnly': True})
            self.assertEqual(scoped['featureAssetsCompared'], 1)
            self.assertEqual(scoped['scope']['mode'], 'ALL_INDEXED_BLACK_WHITE')
            self.assertEqual([item['name'] for item in scoped['items']], ['791012V01.png'])
            self.assertGreaterEqual(scoped['items'][0]['geometricInliers'], 8)
            with self.assertRaises(IndexErrorSafe):
                index.handle({**request, 'blackWhiteOnly': 'true'})
        finally:
            index.close()

    def test_client_paths_invalid_id_and_literal_wildcards(self):
        (self.root/'foo_one.png').write_bytes(raster())
        (self.root/'fooXone.png').write_bytes(raster())
        self.request('refresh')
        self.assertEqual(self.request('search',query='foo_')['total'],1)
        for request in [{'action':'refresh','roots':[]},{'action':'search','query':'x','path':str(self.base)}]:
            with self.assertRaises(IndexErrorSafe) as error:self.index.handle(request)
            self.assertEqual(error.exception.code,'CLIENT_PATHS_NOT_ALLOWED')
        with self.assertRaises(IndexErrorSafe):self.request('preview',assetId='../escape')

    def test_duplicate_files_are_distinct_review_candidates(self):
        for name in ['791012V01-copy1.png','791012V01-copy2.png']:
            (self.root/name).write_bytes(raster())
        self.request('refresh');self.request('features')
        result=self.request('search',query='791012V01')
        self.assertEqual(result['total'],2)
        self.assertNotEqual(result['items'][0]['assetId'],result['items'][1]['assetId'])
        self.assertTrue(all(item['needsHumanReview'] for item in result['items']))

    def test_black_white_legacy_codes_keep_exact_raster_variants_for_review(self):
        variant = self.root / 'second-date'
        variant.mkdir()
        for folder, filename in [(self.root, '138644.JPG'), (self.root, '138644-detail.png'),
                                 (self.root, 'WP18825025.png'), (variant, 'WP18825025.png'),
                                 (self.root, 'B240263.png'), (self.root, '20260001.png')]:
            (folder / filename).write_bytes(raster())
        (self.root / '138644.pdf').write_bytes(b'%PDF-placeholder')
        self.request('refresh')
        self.request('features')
        self.assertFalse(list(self.index.db.execute('SELECT 1 FROM asset_design_tokens WHERE token=?', ('138644',))))
        for code, count in [('138644', 1), ('wp18825025', 2), ('B240263', 1), ('20260001', 1)]:
            items = self.request('search', query=code, blackWhiteOnly=True)['items']
            self.assertEqual(len(items), count)
            self.assertEqual(len({item['assetId'] for item in items}), count)
            for item in items:
                self.assertEqual(item['designNos'], [code.upper()])
                self.assertTrue(item['needsHumanReview'])
        self.assertEqual(self.request('search', query='138644')['total'], 3)
        visual = self.request('shortlist', imageBase64=base64.b64encode(raster()).decode(), blackWhiteOnly=True)['items']
        self.assertIn('138644', {code for item in visual for code in item['designNos']})

    def test_unavailable_root_preserves_but_hides_assets_until_scanned(self):
        (self.root/'791012V01.png').write_bytes(raster())
        self.request('refresh')
        relocated=self.base/'temporarily-offline'
        self.root.rename(relocated)
        missing=self.request('refresh')
        self.assertEqual(missing['deleted'],0)
        self.assertEqual(self.request('search',query='791012V01')['total'],0)
        relocated.rename(self.root)
        self.request('refresh')
        self.assertEqual(self.request('search',query='791012V01')['total'],1)

    def test_invalid_raster_keeps_manual_filename_path_and_blank_query_has_no_match(self):
        (self.root/'791012V01-invalid.png').write_bytes(b'not a raster')
        self.request('refresh')
        self.assertEqual(self.request('features')['failed'],1)
        item=self.request('search',query='791012V01')['items'][0]
        self.assertEqual(item['featureState'],'ERROR')
        blank=io.BytesIO();Image.new('RGB',(128,128),'white').save(blank,format='PNG')
        query=self.request('shortlist',imageBase64=base64.b64encode(blank.getvalue()).decode())
        self.assertFalse(query['queryInformative'])
        self.assertEqual(query['items'],[])


    def test_cli_chinese_output_is_utf8_even_with_non_utf8_inherited_pipe_encoding(self):
        (self.root/'791012V01-中文.png').write_bytes(raster())
        self.request('refresh')
        config_path=self.base/'config.json'
        config_path.write_text(json.dumps({'indexDir':str(self.base/'private-index'),'roots':[{'id':'black-white','path':str(self.root)}]}),encoding='utf-8')
        environment=dict(os.environ)
        environment['PYTHONUTF8']='0';environment['PYTHONIOENCODING']='cp1252'
        result=subprocess.run([sys.executable,'-B',str(Path(__file__).with_name('business_image_index.py')),'--config',str(config_path)],input=b'{"action":"search","query":"791012V01"}',capture_output=True,env=environment,timeout=30)
        self.assertEqual(result.returncode,0)
        response=json.loads(result.stdout.decode('utf-8'))
        self.assertEqual(response['items'][0]['name'],'791012V01-中文.png')

    def test_unreadable_directory_scan_does_not_delete_previously_indexed_files(self):
        (self.root/'791012V01.png').write_bytes(raster())
        self.request('refresh')
        def unreadable_walk(*args,**kwargs):
            if kwargs.get('onerror'):kwargs['onerror'](PermissionError('synthetic access denied'))
            return iter([])
        with mock.patch('business_image_index.os.walk',side_effect=unreadable_walk):
            result=self.request('refresh')
        self.assertFalse(result['complete'])
        self.assertEqual(result['deleted'],0)
        self.assertEqual(self.request('search',query='791012V01')['total'],1)

    def test_retargeted_root_id_does_not_keep_old_feature_or_filename_mapping(self):
        (self.root/'791012V01.png').write_bytes(raster())
        self.request('refresh');self.request('features');self.index.close()
        replacement=self.base/'other-business-root';replacement.mkdir()
        (replacement/'790901N01.png').write_bytes(raster(33))
        self.index=BusinessImageIndex({'indexDir':str(self.base/'private-index'),'roots':[{'id':'black-white','path':str(replacement)}]})
        self.assertEqual(self.request('search',query='791012V01')['total'],0)
        self.assertEqual(self.request('status')['featureReady'],0)
        self.request('refresh')
        self.assertEqual(self.request('search',query='790901N01')['total'],1)

    def test_status_reads_while_another_connection_holds_index_writer(self):
        (self.root/'791012V01.png').write_bytes(raster());self.request('refresh')
        config_path=self.base/'config.json'
        config_path.write_text(json.dumps({'indexDir':str(self.base/'private-index'),'roots':[{'id':'black-white','path':str(self.root)}]}),encoding='utf-8')
        self.index.db.execute('BEGIN IMMEDIATE')
        try:
            result=subprocess.run([sys.executable,'-B',str(Path(__file__).with_name('business_image_index.py')),'--config',str(config_path)],input=b'{"action":"status"}',capture_output=True,timeout=5)
        finally:self.index.db.rollback()
        self.assertEqual(result.returncode,0)
        self.assertEqual(json.loads(result.stdout)['metadataTotal'],1)

    def test_preview_remains_available_while_feature_writer_lock_is_held(self):
        (self.root/'791012V01.png').write_bytes(raster());self.request('refresh')
        item=self.request('search',query='791012V01')['items'][0]
        with writer_lock(self.index.index_dir):
            result=self.request('preview',assetId=item['assetId'])
        self.assertTrue(Path(result['previewPath']).is_file())

    def test_mpo_jpeg_first_frame_is_indexed_without_external_renderer(self):
        buffer=io.BytesIO()
        with Image.open(io.BytesIO(raster())) as first:
            with Image.open(io.BytesIO(raster(19))) as second:
                first.convert('RGB').save(buffer,format='MPO',save_all=True,append_images=[second.convert('RGB')])
        with Image.open(io.BytesIO(buffer.getvalue())) as header:self.assertEqual(header.format,'MPO')
        (self.root/'791012V01.jpg').write_bytes(buffer.getvalue());self.request('refresh')
        self.assertEqual(self.request('features')['processed'],1)

    def test_explicit_retry_recovers_index_feature_after_pixel_policy_changes(self):
        (self.root/'791012V01.png').write_bytes(raster());self.request('refresh')
        self.index.max_pixels=1000
        self.assertEqual(self.request('features')['failed'],1)
        self.index.max_pixels=1_000_000
        result=self.request('features',retryErrors=True)
        self.assertEqual(result['retriedErrors'],1)
        self.assertEqual(result['processed'],1)

    def test_large_black_white_jpeg_is_downsampled_before_indexing_and_preview(self):
        jpeg = io.BytesIO()
        png = raster()
        with Image.open(io.BytesIO(png)) as image:
            image.save(jpeg, format='JPEG')
        (self.root / '791012V01.jpg').write_bytes(jpeg.getvalue())
        (self.root / '790901N01.png').write_bytes(png)
        self.index.close()
        self.index = BusinessImageIndex({'indexDir': str(self.base / 'private-index'),
                                         'roots': [{'id': 'black-white', 'path': str(self.root)}],
                                         'maxImagePixels': 40_000, 'maxBlackWhiteJpegPixels': 150_000})
        self.request('refresh')
        self.assertEqual(self.request('features')['processed'], 1)
        self.assertEqual(self.request('status')['featureFailed'], 1)
        reference = self.request('search', query='791012V01')['items'][0]
        self.assertEqual((reference['width'], reference['height']), (360, 360))
        preview = self.request('preview', assetId=reference['assetId'])
        with Image.open(preview['previewPath']) as image:
            self.assertLessEqual(image.width * image.height, 40_000)
        with self.assertRaises(IndexErrorSafe) as error:
            self.request('shortlist', imageBase64=base64.b64encode(jpeg.getvalue()).decode())
        self.assertEqual(error.exception.code, 'IMAGE_PIXEL_LIMIT')


if __name__=='__main__':
    unittest.main(verbosity=2)
