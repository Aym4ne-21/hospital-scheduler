#!/usr/bin/env python3
"""Use the last stable release; a missing first release uses the documented bootstrap."""
import json
import os
import shutil
import sys
import urllib.error
import urllib.request
from pathlib import Path

output = Path(sys.argv[1])
repo = os.environ.get('CIRCLE_PROJECT_USERNAME', 'Aym4ne-21') + '/' + os.environ.get('CIRCLE_PROJECT_REPONAME', 'hospital-scheduler')
headers = {'Accept': 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28'}
if os.environ.get('GH_TOKEN'):
    headers['Authorization'] = 'Bearer ' + os.environ['GH_TOKEN']
try:
    with urllib.request.urlopen(urllib.request.Request(f'https://api.github.com/repos/{repo}/releases/latest', headers=headers)) as response:
        release = json.load(response)
except urllib.error.HTTPError as error:
    if error.code != 404:
        raise
    shutil.copyfile('datasets/benchmark-bootstrap.csv', output)
    print('No stable release yet: using the committed greedy starting-score bootstrap.')
else:
    asset = next((a for a in release['assets'] if a['name'] == 'benchmark-results.csv'), None)
    if asset is None:
        raise SystemExit('Previous release lacks benchmark-results.csv; cannot verify regressions.')
    download_headers = dict(headers, Accept='application/octet-stream')
    with urllib.request.urlopen(urllib.request.Request(asset['url'], headers=download_headers)) as response:
        output.write_bytes(response.read())
    print('Comparing with stable release ' + release['tag_name'])
