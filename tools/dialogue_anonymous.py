"""Fixed Dialogue Pages destination, HTTP receipts and immutable release binding."""
import hashlib
import json
from pathlib import Path
import re
import ssl
from urllib.parse import unquote, urlparse
from urllib.request import HTTPRedirectHandler, HTTPSHandler, ProxyHandler, Request, build_opener

PAGES = 'https://groundsgg.github.io/library-dialogue/maven/'
PREFIX = '/library-dialogue/maven/'


def validate_url(url):
    if not isinstance(url, str) or any(ord(char) <= 32 or ord(char) >= 127 for char in url):
        raise ValueError('ANONYMOUS_URL_POLICY')
    uri = urlparse(url)
    # Reject encoded delimiters/traversal, including nested escaping, before urllib normalization.
    decoded = unquote(uri.path)
    if (uri.scheme != 'https' or uri.netloc != 'groundsgg.github.io' or uri.query or uri.fragment
            or '?' in url or '#' in url or decoded != uri.path or '\\' in decoded
            or uri.params or not re.fullmatch(r'/[A-Za-z0-9._/-]+', decoded)
            or not decoded.startswith(PREFIX)
            or any(part in ('.', '..', '') for part in decoded[len(PREFIX):].split('/'))):
        raise ValueError('ANONYMOUS_URL_POLICY')
    return url


class AnonymousRedirectHandler(HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        validate_url(request.full_url)
        validate_url(new_url)
        redirected = super().redirect_request(request, response, code, message, headers, new_url)
        if redirected is not None:
            for header in ('Authorization', 'Proxy-authorization', 'Cookie'):
                redirected.remove_header(header)
        return redirected


def anonymous_opener():
    # Explicit proxy and trust configuration: never consult ambient proxy/auth/cookie/netrc
    # handlers or SSL_CERT_FILE/SSL_CERT_DIR overrides from the invoking operator.
    trust = ssl.get_default_verify_paths()
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    context.load_verify_locations(cafile=trust.openssl_cafile, capath=trust.openssl_capath)
    return build_opener(ProxyHandler({}), HTTPSHandler(context=context), AnonymousRedirectHandler())


def record(payload):
    return {'size': len(payload), 'sha256': hashlib.sha256(payload).hexdigest(),
            'sha512': hashlib.sha512(payload).hexdigest()}


def fetch(opener, relative, root, receipts):
    url = validate_url(PAGES+relative)
    request = Request(url, headers={'User-Agent': 'dialogue-anonymous-release-verifier'})
    with opener.open(request, timeout=30) as response:
        final = validate_url(response.geturl())
        payload = response.read(128*1024*1024+1)
    if len(payload) > 128*1024*1024:
        raise ValueError('REMOTE_ARTIFACT_LIMIT')
    target = Path(root)/relative
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(payload)
    receipts.append({'requestedUrl': url, 'finalUrl': final, **record(payload)})
    return payload


def read_manifest(payload, version, source_commit):
    from prepare_dialogue_pages import publication_paths, cli_path, validate_identity, canonical_json
    manifest = json.loads(payload)
    if canonical_json(manifest) != payload:
        raise ValueError('ANONYMOUS_MANIFEST_CANONICAL')
    try:
        validate_identity(version, manifest['tag'], manifest['sourceCommit'], manifest['sourceTime'])
        paths = {'maven/'+path for path in publication_paths(version)} | {cli_path(version)}
        if (set(manifest) != {'schemaVersion', 'group', 'version', 'tag', 'sourceCommit', 'sourceTime', 'files', 'cliChecksum'}
                or type(manifest['schemaVersion']) is not int or manifest['schemaVersion'] != 1
                or manifest['group'] != 'gg.grounds'
                or manifest['version'] != version or manifest['sourceCommit'] != source_commit
                or set(manifest['files']) != paths
                or manifest['cliChecksum'].get('path') != cli_path(version)+'.sha256'):
            raise ValueError('ANONYMOUS_MANIFEST_IDENTITY')
        for value in [*manifest['files'].values(), {key: value for key, value in manifest['cliChecksum'].items() if key != 'path'}]:
            if (set(value) != {'size', 'sha256', 'sha512'} or type(value['size']) is not int or value['size'] < 0
                    or not re.fullmatch(r'[a-f0-9]{64}', value['sha256'])
                    or not re.fullmatch(r'[a-f0-9]{128}', value['sha512'])):
                raise ValueError('ANONYMOUS_MANIFEST_RECORD')
    except (KeyError, TypeError, AttributeError) as error:
        raise ValueError('ANONYMOUS_MANIFEST_IDENTITY') from error
    return manifest


def download_release(version, source_commit, root):
    """No fallback repository and no ambient identity; mocked transport proves mechanics only."""
    from prepare_dialogue_pages import cli_path, check_cli_payload, validate_cli_checksum
    if not isinstance(source_commit, str) or not re.fullmatch('[a-f0-9]{40}', source_commit):
        raise ValueError('ANONYMOUS_SOURCE_COMMIT_REQUIRED')
    opener, receipts = anonymous_opener(), []
    relative = f'_releases/{version}/manifest.json'
    payload = fetch(opener, relative, root, receipts)
    manifest = read_manifest(payload, version, source_commit)
    for algorithm in ('sha256', 'sha512'):
        sidecar = fetch(opener, relative+'.'+algorithm, root, receipts)
        if sidecar != (hashlib.new(algorithm, payload).hexdigest()+'\n').encode():
            raise ValueError('ANONYMOUS_MANIFEST_CHECKSUM')
    files = {}
    for path, expected in sorted(manifest['files'].items()):
        content = fetch(opener, path.removeprefix('maven/'), root, receipts)
        if record(content) != expected:
            raise ValueError('ANONYMOUS_PRIMARY_IDENTITY')
        files[path] = content
        for algorithm in ('sha256', 'sha512'):
            sidecar = fetch(opener, path.removeprefix('maven/')+'.'+algorithm, root, receipts)
            if path == cli_path(version) and algorithm == 'sha256':
                # This is the authoritative filename-bearing CLI checksum, never regenerated.
                expected_checksum = {key: value for key, value in manifest['cliChecksum'].items() if key != 'path'}
                if record(sidecar) != expected_checksum:
                    raise ValueError('ANONYMOUS_CLI_CHECKSUM_IDENTITY')
                validate_cli_checksum(content, sidecar, version)
            elif sidecar != (hashlib.new(algorithm, content).hexdigest()+'\n').encode():
                raise ValueError('ANONYMOUS_PRIMARY_CHECKSUM')
    cli = cli_path(version)
    check_cli_payload(files[cli], version, {path.removeprefix('maven/'): value for path, value in files.items() if path != cli})
    Path(root).parent.joinpath('http-receipts.json').write_text(json.dumps(receipts, indent=2)+'\n')
    return manifest, Path(root)/cli.removeprefix('maven/'), receipts
