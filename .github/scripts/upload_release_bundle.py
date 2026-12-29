"""Validate and publish one immutable snapshot of the signed Central bundle."""
import base64
import http.client
import io
import json
import os
import re
import secrets
import sys
import time
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from urllib.parse import urlencode, urlsplit

from check_release_bundle import check_bundle

DEPLOYMENT_ID = re.compile(rb"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", re.I)
WAIT_SECONDS = 7200
UPLOAD_TIMEOUT = 600
STATUS_TIMEOUT = 60
RETRY_STATUSES = {408, 429}
PORTAL = 'Check the Central portal before rerunning.'
NETWORK_ERRORS = (OSError, http.client.HTTPException)


def publish(path, version, base_url='https://central.sonatype.com', timeout=WAIT_SECONDS, interval=10):
    data = Path(path).read_bytes()
    check_bundle(io.BytesIO(data), version)
    user = os.environ.get('CENTRAL_USERNAME', '')
    token = os.environ.get('CENTRAL_TOKEN', '')
    if not user.strip() or not token.strip():
        raise ValueError('CENTRAL_USERNAME and CENTRAL_TOKEN must be set and non-blank')
    encoded = base64.b64encode(f'{user}:{token}'.encode()).decode()
    url = urlsplit(base_url)
    connection = http.client.HTTPSConnection if url.scheme == 'https' else http.client.HTTPConnection

    def redact(text):
        for value in (encoded, token, user):
            if value:
                text = text.replace(value, '[redacted]')
        return text

    def post(action, query, seconds, body=b'', content_type='application/json'):
        client = connection(url.netloc, timeout=seconds)
        try:
            client.request('POST', f'/api/v1/publisher/{action}?{urlencode(query)}', body,
                           {'Authorization': 'Bearer ' + encoded, 'Content-Type': content_type})
            response = client.getresponse()
            return response.status, response.read()
        finally:
            client.close()

    boundary = secrets.token_hex(24)
    header = (f'--{boundary}\r\nContent-Disposition: form-data; name="bundle"; filename="central-bundle.zip"\r\n'
              'Content-Type: application/zip\r\n\r\n')
    body = header.encode() + data + f'\r\n--{boundary}--\r\n'.encode()
    try:
        status, reply = post('upload', {'name': f'topolith-{version}', 'publishingType': 'AUTOMATIC'},
                             UPLOAD_TIMEOUT, body, f'multipart/form-data; boundary={boundary}')
    except NETWORK_ERRORS:
        raise RuntimeError(f'Upload response lost. {PORTAL}') from None
    if 400 <= status < 500 and status != 408:
        detail = redact(reply.decode('utf-8', 'replace').strip())
        message = f'Upload rejected with HTTP {status}: {detail}' if detail else f'Upload rejected with HTTP {status}'
        raise RuntimeError(message)
    if not 200 <= status < 300 or not DEPLOYMENT_ID.fullmatch(reply.strip()):
        raise RuntimeError(f'Upload returned HTTP {status} without confirmation. {PORTAL}')
    deployment = reply.decode().strip()
    print(f'Central deployment {deployment}', flush=True)
    deadline = time.monotonic() + timeout
    while (remaining := deadline - time.monotonic()) > 0:
        try:
            status, reply = post('status', {'id': deployment}, min(remaining, STATUS_TIMEOUT))
        except NETWORK_ERRORS:
            status = 503
        if 200 <= status < 300:
            try:
                result = json.loads(reply)
            except (json.JSONDecodeError, UnicodeDecodeError):
                result = None
            state = None
            reported = result.get('deploymentId', deployment) if isinstance(result, dict) else None
            if isinstance(reported, str) and reported.lower() == deployment.lower():
                state = result.get('deploymentState')
            if state == 'PUBLISHED':
                return
            if state == 'FAILED':
                errors = redact(str(result.get('errors', {})))
                raise RuntimeError(f'Publication failed: {errors}')
        elif status not in RETRY_STATUSES and status < 500:
            raise RuntimeError(f'Status returned HTTP {status}. {PORTAL}')
        time.sleep(max(0, min(interval, deadline - time.monotonic())))
    raise RuntimeError(f'Publication timed out. {PORTAL}')


if __name__ == '__main__':
    if len(sys.argv) != 3:
        sys.exit('Usage: upload_release_bundle.py <zip> <version>')
    try:
        publish(*sys.argv[1:])
    except (OSError, RuntimeError, ValueError, KeyError, ET.ParseError, zipfile.BadZipFile) as exc:
        sys.exit(f'ERROR: {exc}')
