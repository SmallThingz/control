"""Fresh one-shot issuer through the configured cloud HTTPS egress proxy.

Original issuer remains byte-pinned. Endpoint, request, validation and private
outputs are unchanged. No fallback, redirects, repeated request or trust waiver.
The prior unknown direct allocation attempt remains unknown.
"""
import hashlib
import http.client
import os
from pathlib import Path
import ssl
import urllib.parse

SOURCE=Path('/workspace/control/.tmp/provision-control-qa-quick-tunnel.py')
PIN='72f4abcf2ec29553490e5e621daddd5225fa785be132a26bc1b688dde41954a8'

def configured_proxy_connection(context):
    proxy=urllib.parse.urlsplit(os.environ.get('HTTPS_PROXY') or os.environ.get('https_proxy') or '')
    if not (proxy.scheme=='http' and proxy.hostname and proxy.username is None and
            proxy.password is None and proxy.path in ('','/') and not proxy.query and not proxy.fragment):
        raise OSError('configured_proxy_profile_unsupported')
    if not context.check_hostname or context.verify_mode!=ssl.CERT_REQUIRED:
        raise OSError('tls_verification_required')
    connection=http.client.HTTPSConnection(proxy.hostname,proxy.port or 80,timeout=15,context=context)
    connection.set_tunnel('api.trycloudflare.com',443)
    try:
        connection.connect()
    except Exception:
        connection.close()
        raise
    return connection

raw=SOURCE.read_bytes()
assert hashlib.sha256(raw).hexdigest()==PIN
old='connection = http.client.HTTPSConnection(HOST, port=443, timeout=15, context=context)'
text=raw.decode('utf-8');assert text.count(old)==1
new="connection = configured_proxy_connection(context)\n        receipt.update(transport_profile='configured_http_proxy_connect', tls_verified_before_request=True, prior_unresolved_attempt_receipt_sha256='5cf68415a1dc754e6c7d0dc6561af26d3fc58f3bd323d355b765c58fb9937f37', fresh_attempt_after_explicit_continuation=True)"
exec(compile(text.replace(old,new),str(SOURCE)+'[configured-proxy-profile]','exec'),
     {'__name__':'__main__','__file__':str(SOURCE),'configured_proxy_connection':configured_proxy_connection})
