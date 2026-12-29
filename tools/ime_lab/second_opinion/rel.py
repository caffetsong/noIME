# rel.py get|put NAME [FILE] : keep the converted models in one draft release (not public) of this repository.
# Needs GITHUB_TOKEN and GITHUB_REPOSITORY.
import json, os, sys, time, urllib.request
repo, token = os.environ['GITHUB_REPOSITORY'], os.environ['GITHUB_TOKEN']
TITLE = 'second-opinion staging (draft, not a release)'
def call(method, url, body=None, ctype='application/json', accept='application/vnd.github+json'):
    req = urllib.request.Request(url, data=body, method=method, headers={
        'Authorization': f'Bearer {token}', 'Accept': accept, 'Content-Type': ctype, 'User-Agent': 'second-opinion'})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(req, timeout=600) as f: return f.read()
        except Exception as e:
            if attempt == 4 or (hasattr(e, 'code') and 400 <= e.code < 500 and e.code != 429): raise
            print('retry', method, url.split('?')[0], e, flush=True); time.sleep(30 * (attempt + 1))
def release():
    for page in range(1, 6):
        for r in json.loads(call('GET', f'https://api.github.com/repos/{repo}/releases?per_page=100&page={page}')):
            if r['draft'] and r['name'] == TITLE: return r
    return json.loads(call('POST', f'https://api.github.com/repos/{repo}/releases', json.dumps(
        {'tag_name': 'second-opinion-staging', 'name': TITLE, 'draft': True, 'prerelease': True,
         'body': 'Converted second models for the pause (tools/ime_lab/second_opinion). Draft only; never published.'}).encode()))
mode, name = sys.argv[1], sys.argv[2]
r = release()
assets = {a['name']: a for a in json.loads(call('GET', f"https://api.github.com/repos/{repo}/releases/{r['id']}/assets?per_page=100"))}
if mode == 'get':
    data = call('GET', assets[name]['url'], accept='application/octet-stream')
    open(sys.argv[3] if len(sys.argv) > 3 else name, 'wb').write(data); print('got', name, len(data))
else:
    if name in assets: call('DELETE', assets[name]['url'])
    data = open(sys.argv[3], 'rb').read()
    call('POST', f"https://uploads.github.com/repos/{repo}/releases/{r['id']}/assets?name={name}", data, 'application/octet-stream')
    print('put', name, len(data))
