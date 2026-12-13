import hashlib
import io
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import urllib.error

SPEC = importlib.util.spec_from_file_location('delivery', Path(__file__).parents[1] / 'publish-release.py')
delivery = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(delivery)
SHA = 'a' * 40


class GitHub:
    def __init__(self):
        self.calls = []
        self.head = SHA
        self.tag_sha = SHA
        self.comparison = 'identical'
        self.release = None
        self.fail_upload = False
        self.asset_bytes = {}
        self.publication_response = lambda release: release

    def asset(self, name, data):
        url = 'https://api.github.com/repos/example/scheduler/releases/assets/' + str(len(self.asset_bytes) + 1)
        self.asset_bytes[url] = data
        return {'name': name, 'size': len(data), 'state': 'uploaded', 'url': url}

    def published(self, files):
        self.release = {'id': 1, 'tag_name': 'v1.2.3', 'draft': False, 'prerelease': False,
                        'published_at': '2026-12-13T19:00:00Z', 'body': 'Source commit: ' + SHA,
                        'html_url': 'https://github.com/example/release',
                        'assets': [self.asset(file.name, file.read_bytes()) for file in files]}

    def __call__(self, url, method='GET', payload=None, content_type=None):
        self.calls.append((url, method, payload))
        if url.endswith('/git/ref/heads/main'):
            return {'object': {'sha': self.head}}
        if '/git/ref/tags/v' in url:
            return {'object': {'type': 'tag', 'sha': 'annotated'}}
        if url.endswith('/git/tags/annotated'):
            return {'object': {'type': 'commit', 'sha': self.tag_sha}}
        if '/compare/' in url:
            return {'status': self.comparison}
        if method == 'GET' and url in self.asset_bytes:
            assert content_type == 'application/octet-stream'
            return self.asset_bytes[url]
        if '/releases/tags/' in url:
            if self.release is not None:
                return self.release
            raise urllib.error.HTTPError(url, 404, 'Not found', {}, io.BytesIO())
        if url.startswith('https://uploads.github.com/'):
            if self.fail_upload:
                raise OSError('Upload interrupted')
            asset = self.asset(urllib.parse.unquote(url.split('?name=')[1]), payload)
            self.release['assets'].append(asset)
            return asset
        if method == 'DELETE':
            return None
        if method in ('POST', 'PATCH'):
            if '/git/refs/' in url:
                return {'object': {'sha': self.head}}
            if self.release is None:
                self.release = {'id': 1, 'assets': [], 'html_url': 'https://github.com/example/release',
                                'upload_url': 'https://uploads.github.com/repos/example/assets{?name,label}'}
            self.release.update(payload)
            if payload.get('draft') is False:
                self.release['published_at'] = '2026-12-13T19:00:00Z'
                return self.publication_response(dict(self.release))
            return dict(self.release)
        raise AssertionError('Unexpected API request: ' + url)

    def writes(self):
        return [call for call in self.calls if call[1] != 'GET']


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.installers = self.root / 'installers'
        self.installers.mkdir()
        # Unit-test byte fixtures, not real generated installers.
        for name in ('HospitalScheduler.msi', 'hospital.deb'):
            (self.installers / name).write_bytes(b'installer fixture')
        self.benchmarks = self.root / 'benchmarks'
        for algorithm in delivery.ALGORITHMS:
            folder = self.benchmarks / algorithm
            folder.mkdir(parents=True)
            (folder / 'results.csv').write_text(','.join(delivery.BENCHMARK_HEADER) + '\n' + algorithm + ',six,0,22,50\n')
        self.env = {'CIRCLE_TAG': 'v1.2.3', 'CIRCLE_SHA1': SHA,
                    'CIRCLE_PROJECT_USERNAME': 'example', 'CIRCLE_PROJECT_REPONAME': 'scheduler'}
        self.files = delivery.prepare_assets(self.env, self.installers, self.benchmarks, self.root / 'release')

    def test_manifest_and_checksums_include_installers_dataset_and_instructions(self):
        manifest = json.loads((self.root / 'release/release-manifest.json').read_text())
        self.assertEqual(SHA, manifest['commit'])
        for file in self.files:
            if file.name in manifest['sha256']:
                self.assertEqual(hashlib.sha256(file.read_bytes()).hexdigest(), manifest['sha256'][file.name])
        self.assertIn('release-manifest.json', (self.root / 'release/SHA256SUMS').read_text())

    def test_missing_installers_and_missing_benchmarks_fail_preflight(self):
        (self.installers / 'hospital.deb').unlink()
        with self.assertRaises(ValueError):
            delivery.prepare_assets(self.env, self.installers, self.benchmarks, self.root / 'release')
        (self.installers / 'hospital.deb').write_bytes(b'fixture')
        (self.benchmarks / 'sa.v1/results.csv').unlink()
        with self.assertRaises(FileNotFoundError):
            delivery.prepare_assets(self.env, self.installers, self.benchmarks, self.root / 'release')

    def test_wrong_branch_tag_sha_and_windows_versions_are_rejected(self):
        for fields in ({'CIRCLE_TAG': '', 'CIRCLE_BRANCH': 'develop'}, {'CIRCLE_TAG': 'latest'},
                       {'CIRCLE_TAG': 'v256.1.1'}, {'CIRCLE_TAG': 'v1.2.65536'}, {'CIRCLE_SHA1': 'bad'}):
            with self.assertRaises(ValueError):
                delivery.release_identity(dict(self.env, **fields))

    def test_annotated_tag_release_uploads_to_draft_before_publication(self):
        api = GitHub()
        delivery.publish(self.env, self.files, api)
        writes = api.writes()
        self.assertTrue(writes[0][2]['draft'])
        self.assertEqual({'draft': False, 'make_latest': 'legacy'}, writes[-1][2])
        self.assertEqual(len(self.files), sum(url.startswith('https://uploads.github.com/') for url, _, _ in writes))

    def test_failed_upload_never_publishes_the_draft(self):
        api = GitHub()
        api.fail_upload = True
        with self.assertRaises(OSError):
            delivery.publish(self.env, self.files, api)
        self.assertFalse(any(payload and isinstance(payload, dict) and payload.get('draft') is False for _, _, payload in api.writes()))

    def test_conflicting_published_version_is_never_changed(self):
        api = GitHub()
        api.release = {'draft': False, 'body': 'Source commit: ' + 'b' * 40, 'assets': []}
        with self.assertRaises(ValueError):
            delivery.publish(self.env, self.files, api)
        self.assertEqual([], api.writes())

    def test_same_commit_rerun_preserves_published_assets(self):
        api = GitHub()
        api.published(self.files)
        delivery.publish(self.env, self.files, api)
        self.assertEqual([], api.writes())

    def test_valid_published_assets_survive_a_nondeterministic_installer_rebuild(self):
        api = GitHub()
        api.published(self.files)
        self.files[0].write_bytes(b'different bytes from rebuilding the same commit')
        delivery.publish(self.env, self.files, api)
        self.assertEqual([], api.writes())

    def test_binary_asset_download_uses_raw_bytes_and_octet_stream_accept(self):
        response = io.BytesIO(b'\x00binary asset')
        response.status = 200

        def exercise_transport(env, files, call):
            self.assertEqual(b'\x00binary asset', call('https://api.github.com/example/asset',
                                                    'GET', None, 'application/octet-stream'))

        with patch.dict(delivery.os.environ, dict(self.env, GH_TOKEN='unit-test-token'), clear=True), \
                patch('sys.argv', ['publish-release.py']), \
                patch.object(delivery, 'prepare_assets', return_value=self.files), \
                patch.object(delivery, 'publish', side_effect=exercise_transport), \
                patch('urllib.request.urlopen', return_value=response) as open_url:
            delivery.main()
        self.assertEqual('application/octet-stream', open_url.call_args.args[0].get_header('Accept'))

    def test_malformed_existing_release_response_cannot_create_a_duplicate(self):
        api = GitHub()
        api.release = {}
        with self.assertRaises(ValueError):
            delivery.publish(self.env, self.files, api)
        self.assertEqual([], api.writes())

    def test_one_byte_msi_is_rejected_without_changing_published_release(self):
        api = GitHub()
        api.published(self.files)
        msi = next(asset for asset in api.release['assets'] if asset['name'].endswith('.msi'))
        api.asset_bytes[msi['url']] = b'x'
        msi['size'] = 1
        with self.assertRaises(ValueError):
            delivery.publish(self.env, self.files, api)
        self.assertEqual([], api.writes())

    def test_missing_corrupt_truncated_and_mismatched_assets_are_rejected(self):
        for mode in ('missing', 'corrupt', 'truncated', 'manifest', 'manifest_hash',
                     'checksums', 'checksum_hash', 'duplicate', 'not_uploaded'):
            with self.subTest(mode=mode):
                api = GitHub()
                api.published(self.files)
                asset = next(a for a in api.release['assets'] if a['name'].endswith('.msi'))
                if mode == 'missing':
                    api.release['assets'].remove(asset)
                elif mode == 'corrupt':
                    api.asset_bytes[asset['url']] = b'x' * asset['size']
                elif mode == 'truncated':
                    api.asset_bytes[asset['url']] = b'x'
                elif mode == 'duplicate':
                    api.release['assets'].append(dict(asset))
                elif mode == 'not_uploaded':
                    asset['state'] = 'starter'
                else:
                    name = 'release-manifest.json' if mode.startswith('manifest') else 'SHA256SUMS'
                    asset = next(a for a in api.release['assets'] if a['name'] == name)
                    if mode.startswith('manifest'):
                        manifest = json.loads(api.asset_bytes[asset['url']])
                        if mode == 'manifest':
                            manifest['commit'] = 'b' * 40
                        else:
                            manifest['sha256']['HospitalScheduler.msi'] = '0' * 64
                        data = json.dumps(manifest).encode()
                    elif mode == 'checksum_hash':
                        data = b'0' * 64 + api.asset_bytes[asset['url']][64:]
                    else:
                        data = api.asset_bytes[asset['url']].replace(b'  ', b' x', 1)
                    api.asset_bytes[asset['url']] = data
                    asset['size'] = len(data)
                with self.assertRaises(ValueError):
                    delivery.publish(self.env, self.files, api)
                self.assertEqual([], api.writes())

    def test_final_draft_wrong_identity_and_unpublished_responses_never_report_success(self):
        for overrides in ({'draft': True}, {'tag_name': 'v9.9.9'}, {'id': 2},
                          {'published_at': None}, {'prerelease': True}, {'body': ''}):
            with self.subTest(overrides=overrides):
                api = GitHub()
                api.publication_response = lambda release: dict(release, **overrides)
                with patch('builtins.print') as output, self.assertRaises(ValueError):
                    delivery.publish(self.env, self.files, api)
                output.assert_not_called()

    def test_ambiguous_publication_response_does_not_create_duplicate_on_retry(self):
        api = GitHub()
        api.publication_response = lambda release: None
        with self.assertRaises(ValueError):
            delivery.publish(self.env, self.files, api)
        writes_before_retry = list(api.writes())
        delivery.publish(self.env, self.files, api)
        self.assertEqual(writes_before_retry, api.writes())
        self.assertEqual(1, sum(method == 'POST' and url.endswith('/releases')
                                for url, method, _ in api.writes()))

    def test_stale_main_wrong_tag_and_unintegrated_sources_cannot_publish(self):
        api = GitHub()
        api.head = 'b' * 40
        with self.assertRaises(ValueError):
            delivery.publish(dict(self.env, CIRCLE_TAG='', CIRCLE_BRANCH='main'), self.files, api)
        self.assertEqual([], api.writes())
        for attribute, value in (('tag_sha', 'b' * 40), ('comparison', 'diverged')):
            api = GitHub()
            setattr(api, attribute, value)
            with self.assertRaises(ValueError):
                delivery.publish(self.env, self.files, api)
            self.assertEqual([], api.writes())

    def test_main_updates_latest_only_after_uploads(self):
        api = GitHub()
        delivery.publish(dict(self.env, CIRCLE_TAG='', CIRCLE_BRANCH='main'), self.files, api)
        writes = api.writes()
        self.assertTrue(writes[0][2]['prerelease'])
        self.assertTrue(writes[-2][0].endswith('/git/refs/tags/latest'))
        self.assertEqual({'sha': SHA, 'force': True}, writes[-2][2])
        self.assertEqual({'draft': False, 'make_latest': 'false'}, writes[-1][2])

    def test_dry_run_uses_no_credentials_and_no_network(self):
        arguments = ['publish-release.py', '--dry-run', '--installers', str(self.installers),
                     '--benchmarks', str(self.benchmarks), '--output', str(self.root / 'dry-run')]
        with patch.dict(delivery.os.environ, self.env, clear=True), patch('sys.argv', arguments), \
                patch('urllib.request.urlopen', side_effect=AssertionError('No network allowed')):
            delivery.main()


if __name__ == '__main__':
    unittest.main()
