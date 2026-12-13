#!/usr/bin/env python3
"""Deliver verified installers. No network writes occur before local/source checks."""
import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import urllib.error
import urllib.parse
import urllib.request

ALGORITHMS = ('greedy.v1', 'bb.v1', 'hc.v1', 'sa.v1', 'tabu.v1', 'ga.v1', 'memetic.v1')
BENCHMARK_HEADER = ['algorithm', 'instance', 'hard_violations', 'soft_cost', 'runtime_ms']


def release_identity(env):
    sha = env.get('CIRCLE_SHA1', '')
    if not re.fullmatch(r'[0-9a-f]{40}', sha):
        raise ValueError('CIRCLE_SHA1 must identify the exact verified commit')
    tag = env.get('CIRCLE_TAG')
    if tag:
        if not re.fullmatch(r'v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)', tag):
            raise ValueError('Only vMAJOR.MINOR.PATCH release tags are supported')
        if any(int(n) > limit for n, limit in zip(tag[1:].split('.'), (255, 255, 65535))):
            raise ValueError('Version exceeds Windows MSI version limits')
    elif env.get('CIRCLE_BRANCH') == 'main':
        tag = 'latest'
    else:
        raise ValueError('Publication requires main or a version tag')
    return tag, sha


def prepare_assets(env, installers, benchmarks, output):
    tag, sha = release_identity(env)
    files = []
    for suffix in ('.msi', '.deb'):
        found = sorted(installers.rglob('*' + suffix))
        if len(found) != 1 or found[0].stat().st_size == 0:
            raise ValueError('Exactly one nonempty ' + suffix + ' installer is required')
        files.extend(found)
    output.mkdir(parents=True, exist_ok=True)
    rows = []
    for algorithm in ALGORITHMS:
        with (benchmarks / algorithm / 'results.csv').open(newline='', encoding='utf-8') as stream:
            reader = csv.reader(stream)
            if next(reader, None) != BENCHMARK_HEADER:
                raise ValueError('Invalid benchmark header for ' + algorithm)
            measured = list(reader)
            if not measured or any(len(row) != 5 or row[0] != algorithm for row in measured):
                raise ValueError('Missing or invalid measured rows for ' + algorithm)
            rows.extend(measured)
    with (output / 'benchmark-results.csv').open('w', newline='', encoding='utf-8') as stream:
        writer = csv.writer(stream)
        writer.writerow(BENCHMARK_HEADER)
        writer.writerows(rows)
    shutil.copyfile('datasets/demo-6.json', output / 'demo-6.json')
    shutil.copyfile('docs/ci-cd.md', output / 'INSTALLATION.md')
    files += [output / name for name in ('benchmark-results.csv', 'demo-6.json', 'INSTALLATION.md')]
    digests = {file.name: hashlib.sha256(file.read_bytes()).hexdigest() for file in files}
    if len(digests) != len(files):
        raise ValueError('Release asset filenames must be unique')
    manifest = output / 'release-manifest.json'
    manifest.write_text(json.dumps({'tag': tag, 'commit': sha, 'sha256': digests}, indent=2) + '\n', encoding='utf-8')
    files.append(manifest)
    checksum = output / 'SHA256SUMS'
    checksum.write_text(''.join(hashlib.sha256(file.read_bytes()).hexdigest() + '  ' + file.name + '\n'
                                 for file in sorted(files)), encoding='utf-8')
    return files + [checksum]


def tag_commit(base, tag, call):
    obj = call(base + '/git/ref/tags/' + urllib.parse.quote(tag, safe=''))['object']
    for _ in range(8):
        if obj['type'] == 'commit':
            return obj['sha']
        if obj['type'] != 'tag':
            break
        obj = call(base + '/git/tags/' + obj['sha'])['object']
    raise ValueError('Release tag must resolve to a commit')


def validate_release(release, tag, sha, draft, release_id=None):
    if (not isinstance(release, dict) or type(release.get('id')) is not int or release['id'] <= 0
            or (release_id is not None and release['id'] != release_id)
            or release.get('tag_name') != tag or release.get('draft') is not draft
            or release.get('prerelease') is not (tag == 'latest')
            or not isinstance(release.get('body'), str)
            or 'Source commit: ' + sha not in release['body'].splitlines()
            or not isinstance(release.get('html_url'), str) or not release['html_url']
            or (not draft and (not isinstance(release.get('published_at'), str)
                               or not release['published_at']))):
        raise ValueError('GitHub did not confirm the expected release identity and publication state')


def verify_published_assets(release, files, tag, sha, call):
    expected = {file.name for file in files}
    assets = release.get('assets')
    if not isinstance(assets, list) or any(not isinstance(asset, dict) for asset in assets):
        raise ValueError('Invalid published asset list')
    indexed = {asset.get('name'): asset for asset in assets}
    if len(indexed) != len(assets) or not expected.issubset(indexed):
        raise ValueError('Missing or duplicate published assets; release left unchanged')

    def download(name):
        asset = indexed[name]
        if asset.get('state') != 'uploaded' or not isinstance(asset.get('url'), str):
            raise ValueError('Unconfirmed published asset: ' + name)
        data = call(asset['url'], 'GET', None, 'application/octet-stream')
        if not isinstance(data, bytes) or not data or len(data) != asset.get('size'):
            raise ValueError('Truncated or invalid published asset: ' + name)
        return data

    manifest_bytes = download('release-manifest.json')
    manifest = json.loads(manifest_bytes)
    payload_names = expected - {'release-manifest.json', 'SHA256SUMS'}
    if (not isinstance(manifest, dict) or manifest.get('tag') != tag or manifest.get('commit') != sha
            or not isinstance(manifest.get('sha256'), dict)
            or set(manifest['sha256']) != payload_names):
        raise ValueError('Published manifest does not match the expected source and assets')
    measured = {name: hashlib.sha256(download(name)).hexdigest() for name in sorted(payload_names)}
    if measured != manifest['sha256']:
        raise ValueError('Published asset does not match its manifest; release left unchanged')
    measured['release-manifest.json'] = hashlib.sha256(manifest_bytes).hexdigest()
    checksums = {}
    for line in download('SHA256SUMS').decode('utf-8').splitlines():
        match = re.fullmatch(r'([0-9a-f]{64})  (.+)', line)
        if not match or match[2] in checksums:
            raise ValueError('Invalid published SHA256SUMS')
        checksums[match[2]] = match[1]
    if checksums != measured:
        raise ValueError('Published checksums do not match the assets and manifest')


def publish(env, files, call):
    tag, sha = release_identity(env)
    repo = env['CIRCLE_PROJECT_USERNAME'] + '/' + env['CIRCLE_PROJECT_REPONAME']
    base = 'https://api.github.com/repos/' + repo
    marker = 'Source commit: ' + sha
    main_sha = call(base + '/git/ref/heads/main')['object']['sha']
    if tag == 'latest':
        if sha != main_sha:
            raise ValueError('Stale main pipeline cannot replace latest')
    else:
        if tag_commit(base, tag, call) != sha:
            raise ValueError('Version tag differs from the verified source commit')
        comparison = call(base + '/compare/' + sha + '...' + main_sha)
        if comparison['status'] not in ('identical', 'ahead'):
            raise ValueError('Version release commit must be integrated into main')
    try:
        release = call(base + '/releases/tags/' + tag)
    except urllib.error.HTTPError as error:
        if error.code != 404:
            raise
        error.close()
        release = None
    if release is not None and (not isinstance(release, dict) or type(release.get('draft')) is not bool
                                or type(release.get('id')) is not int or release.get('tag_name') != tag):
        raise ValueError('Unexpected GitHub release response; no release created')
    if release and not release['draft']:
        if marker in (release.get('body') or '').splitlines():
            validate_release(release, tag, sha, False)
            verify_published_assets(release, files, tag, sha, call)
            print('Already published this commit; existing assets preserved: ' + release['html_url'])
            return
        if tag != 'latest':
            raise ValueError('Published version releases are immutable; choose a new version')
    if release and release['draft'] and marker not in release.get('body', '').splitlines():
        raise ValueError('Existing draft belongs to another commit; review it manually')
    payload = {'tag_name': tag, 'target_commitish': sha, 'name': 'Hospital Scheduler ' + tag,
               'body': marker + '\n\nBundled Java 17 installers, synthetic dataset, checksums and PostgreSQL instructions.',
               'draft': True, 'prerelease': tag == 'latest'}
    if release:
        release = call(base + '/releases/' + str(release['id']), 'PATCH', payload)
    else:
        release = call(base + '/releases', 'POST', payload)
    validate_release(release, tag, sha, True)
    for file in files:
        old = next((asset for asset in release['assets'] if asset['name'] == file.name), None)
        if old:
            call(old['url'], 'DELETE')  # Only a draft can reach this path.
        uploaded = call(release['upload_url'].split('{')[0] + '?name=' + urllib.parse.quote(file.name),
                        'POST', file.read_bytes(), 'application/octet-stream')
        if uploaded.get('state') != 'uploaded' or uploaded.get('size') != file.stat().st_size:
            raise ValueError('Incomplete upload: ' + file.name)
    if tag == 'latest':
        if call(base + '/git/ref/heads/main')['object']['sha'] != sha:
            raise ValueError('main advanced during upload; draft retained for review')
        try:
            call(base + '/git/refs/tags/latest', 'PATCH', {'sha': sha, 'force': True})
        except urllib.error.HTTPError as error:
            if error.code != 404:
                raise
            error.close()
            call(base + '/git/refs', 'POST', {'ref': 'refs/tags/latest', 'sha': sha})
    # Let GitHub select stable latest by semantic version; latest itself is a prerelease.
    published = call(base + '/releases/' + str(release['id']), 'PATCH',
                     {'draft': False, 'make_latest': 'false' if tag == 'latest' else 'legacy'})
    validate_release(published, tag, sha, False, release['id'])
    print('Published ' + published['html_url'])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--installers', type=Path, default=Path('/tmp/installers'))
    parser.add_argument('--benchmarks', type=Path, default=Path('/tmp/benchmarks'))
    parser.add_argument('--output', type=Path, default=Path('/tmp/release'))
    parser.add_argument('--dry-run', action='store_true', help='Validate assets locally; no token or network access')
    args = parser.parse_args()
    files = prepare_assets(os.environ, args.installers, args.benchmarks, args.output)
    if args.dry_run:
        print('Validated local release inputs: ' + ', '.join(file.name for file in files))
        return
    token = os.environ.get('GH_TOKEN')
    if not token:
        raise ValueError('Set GH_TOKEN with repository Contents:write in the restricted release context')

    def request(url, method='GET', payload=None, content_type='application/json'):
        data = json.dumps(payload).encode() if isinstance(payload, dict) else payload
        binary = method == 'GET' and content_type == 'application/octet-stream'
        headers = {'Authorization': 'Bearer ' + token,
                   'Accept': 'application/octet-stream' if binary else 'application/vnd.github+json',
                   'X-GitHub-Api-Version': '2022-11-28', 'Content-Type': content_type}
        with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=headers, method=method), timeout=120) as response:
            if binary:
                return response.read()
            return json.load(response) if response.status != 204 else None

    publish(os.environ, files, request)


if __name__ == '__main__':
    main()
