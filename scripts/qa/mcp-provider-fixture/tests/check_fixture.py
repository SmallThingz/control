"""Static source contract checks, not Android resource/runtime qualification."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

fixture, repo = map(Path, sys.argv[1:])
ns = '{http://schemas.android.com/apk/res/android}'
root = ET.parse(fixture/'AndroidManifest.xml').getroot()
assert root.attrib['package'] == 'app.smallthingz.control.qa.mcpprovider'
app = root.find('application')
assert app.get(ns+'testOnly') == 'true' and app.get(ns+'debuggable') == 'false'
assert app.get(ns+'allowBackup') == 'false'
services = {s.get(ns+'name'): s for s in app.findall('service')}
assert set(services) == {'.PlainProvider', '.MissingDescriptionProvider', '.LongDescriptionProvider'}
assert services['.PlainProvider'].get(ns+'description') == '@string/description_plain'
assert ns+'description' not in services['.MissingDescriptionProvider'].attrib
assert services['.LongDescriptionProvider'].get(ns+'description') == '@string/description_long'
for service in services.values():
    assert service.get(ns+'exported') == 'true'
    assert service.find('intent-filter/action').get(ns+'name') == 'app.smallthingz.mcp.android.BIND_PROVIDER_V1'
activities = {a.get(ns+'name'): a for a in app.findall('activity')}
assert activities['.ConsentActivity'].get(ns+'exported') == 'false'
assert activities['.ConsentActivity'].get(ns+'launchMode') == 'standard'
assert activities['.ConsentActivity'].get(ns+'taskAffinity') == ''
assert activities['.FixtureActivity'].get(ns+'permission') == 'android.permission.DUMP'
assert not root.findall('.//category')  # no launcher/fullscreen entry
assert {p.get(ns+'name') for p in root.findall('uses-permission')} == {'android.permission.HIDE_OVERLAY_WINDOWS'}
resources = {s.get('name'): s.text for s in ET.parse(fixture/'res/values/strings.xml').getroot()}
long = resources['description_long']
assert len(long.encode('utf-8')) > 512
assert all(c in long for c in ['é', '😀', '\u202e', '\u202c', '\u2066', '\u2069', '\u00a0', '\u2003', r'\t', r'\n', r'\u0001'])
for name in ['IAndroidMcpCallback', 'IAndroidMcpProvider']:
    rel = Path('app/smallthingz/mcp/android/v1')/(name+'.aidl')
    assert (fixture/'aidl'/rel).read_bytes() == (repo/'app/src/main/aidl'/rel).read_bytes()
print('Static fixture contract: manifest, description vectors and exact AIDL passed')
