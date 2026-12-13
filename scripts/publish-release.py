#!/usr/bin/env python3
"""Publish already-built installers and evidence; GH_TOKEN is supplied by CircleCI."""
import csv
import json
import os
from pathlib import Path
import urllib.error
import urllib.parse
import urllib.request

token = os.environ.get('GH_TOKEN')
if not token:
    raise SystemExit('Set GH_TOKEN with repository Contents:write permission in CircleCI project settings.')
repo = os.environ['CIRCLE_PROJECT_USERNAME'] + '/' + os.environ['CIRCLE_PROJECT_REPONAME']
base = 'https://api.github.com/repos/' + repo
headers = {'Authorization': 'Bearer ' + token, 'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}
tag = os.environ.get('CIRCLE_TAG') or 'latest'

def request(url, method='GET', payload=None, content_type='application/json'):
    data = json.dumps(payload).encode() if isinstance(payload, dict) else payload
    h = dict(headers, **{'Content-Type': content_type})
    with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=h, method=method)) as response:
        return json.load(response) if response.status != 204 else None

payload = {'tag_name': tag, 'target_commitish': os.environ['CIRCLE_SHA1'], 'name': 'Hospital Scheduler ' + tag,
           'body': 'Linux and Windows installers, sample hospital data and measured optimisation benchmarks.',
           'draft': False, 'prerelease': tag == 'latest'}
try:
    release = request(base + '/releases/tags/' + tag)
except urllib.error.HTTPError as error:
    if error.code != 404:
        raise
    release = request(base + '/releases', 'POST', payload)
else:
    release = request(base + '/releases/' + str(release['id']), 'PATCH', payload)
if tag == 'latest':
    try:
        request(base + '/git/refs/tags/latest', 'PATCH', {'sha': os.environ['CIRCLE_SHA1'], 'force': True})
    except urllib.error.HTTPError as error:
        if error.code != 404:
            raise
        request(base + '/git/refs', 'POST', {'ref': 'refs/tags/latest', 'sha': os.environ['CIRCLE_SHA1']})
root = Path('/tmp/release')
root.mkdir(exist_ok=True)
with (root / 'benchmark-results.csv').open('w', newline='') as output:
    writer = csv.writer(output)
    writer.writerow(['algorithm', 'instance', 'hard_violations', 'soft_cost', 'runtime_ms'])
    for file in sorted(Path('/tmp/benchmarks').glob('*/results.csv')):
        writer.writerows(list(csv.reader(file.open()))[1:])
shutil = __import__('shutil')
shutil.copyfile('datasets/demo-6.json', root / 'demo-6.json')
files = list(root.glob('*')) + list(Path('/tmp/installers').rglob('*.deb')) + list(Path('/tmp/installers').rglob('*.msi'))
if not any(p.suffix == '.deb' for p in files) or not any(p.suffix == '.msi' for p in files):
    raise SystemExit('Both Linux .deb and Windows .msi installers are required.')
for file in files:
    old = next((a for a in release['assets'] if a['name'] == file.name), None)
    if old:
        request(old['url'], 'DELETE')
    request(release['upload_url'].split('{')[0] + '?name=' + urllib.parse.quote(file.name), 'POST', file.read_bytes(), 'application/octet-stream')
print('Published ' + release['html_url'])
