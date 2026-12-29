import importlib.util
import io
import os
import re
import subprocess
import sys
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
RELEASE_YML = ROOT / '.github' / 'workflows' / 'release.yml'
CI_YML = ROOT / '.github' / 'workflows' / 'ci.yml'
ROOT_POM = ROOT / 'pom.xml'
CHANGELOG = ROOT / 'CHANGELOG.md'
CHECK_SCRIPT = Path(__file__).resolve().parent / 'check_release_bundle.py'

POM_NS = {'m': 'http://maven.apache.org/POM/4.0.0'}


def load_check_module():
    spec = importlib.util.spec_from_file_location('check_release_bundle', CHECK_SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def make_fake_pom(group_id, artifact_id, version, license_name='Apache License, Version 2.0', packaging='jar'):
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>{group_id}</groupId>
  <artifactId>{artifact_id}</artifactId>
  <version>{version}</version>
  <packaging>{packaging}</packaging>
  <name>{artifact_id}</name>
  <description>Fake POM for {artifact_id}</description>
  <url>https://github.com/rey5137/topolith</url>
  <licenses>
    <license>
      <name>{license_name}</name>
      <url>https://www.apache.org/licenses/LICENSE-2.0</url>
    </license>
  </licenses>
  <developers>
    <developer>
      <id>rey5137</id>
      <name>Rey Pham</name>
    </developer>
  </developers>
  <scm>
    <url>https://github.com/rey5137/topolith</url>
    <connection>scm:git:https://github.com/rey5137/topolith.git</connection>
    <developerConnection>scm:git:ssh://git@github.com/rey5137/topolith.git</developerConnection>
  </scm>
</project>
"""


def populate_valid_bundle(staging_dir, version='0.1.0'):
    module = load_check_module()
    group_dir = Path(staging_dir) / 'io' / 'github' / 'rey5137'
    artifacts = dict(module.PUBLISHED_ARTIFACTS, **{'topolith-maven-plugin': 'maven-plugin'})
    for artifact_id, packaging in artifacts.items():
        vdir = group_dir / artifact_id / version
        vdir.mkdir(parents=True, exist_ok=True)
        base = f'{artifact_id}-{version}'
        pom_file = vdir / f'{base}.pom'
        pom_file.write_text(make_fake_pom('io.github.rey5137', artifact_id, version, packaging=packaging))
        files = [f'{base}.pom']
        if packaging in ('jar', 'maven-plugin'):
            for suffix in ('.jar', '-sources.jar', '-javadoc.jar'):
                f = vdir / f'{base}{suffix}'
                f.write_bytes(b'fake-jar-bytes')
                files.append(f'{base}{suffix}')
        for filename in files:
            (vdir / f'{filename}.asc').write_text('-----BEGIN PGP SIGNATURE-----\nfake\n-----END PGP SIGNATURE-----\n')
            for ext in ('.md5', '.sha1', '.sha256', '.sha512'):
                (vdir / f'{filename}{ext}').write_text('deadbeef')


class ReleaseTest(unittest.TestCase):
    def test_ac_build_13_maven_plugin_requires_signed_jar_sources_javadoc_and_pom(self):
        checker = load_check_module()
        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            checker.check_bundle(tmp, '0.1.0')
            self.assertEqual('maven-plugin', checker.PUBLISHED_ARTIFACTS['topolith-maven-plugin'])
            version_dir = Path(tmp) / 'io/github/rey5137/topolith-maven-plugin/0.1.0'
            base = 'topolith-maven-plugin-0.1.0'
            for artifact in ('.pom', '.jar', '-sources.jar', '-javadoc.jar'):
                for companion in ('', '.asc', '.md5', '.sha1', '.sha256', '.sha512'):
                    path = version_dir / f'{base}{artifact}{companion}'
                    with self.subTest(file=path.name):
                        content = path.read_bytes()
                        path.unlink()
                        try:
                            with self.assertRaisesRegex(ValueError, r'missing (artifact file|signature|checksum)'):
                                checker.check_bundle(tmp, '0.1.0')
                        finally:
                            path.write_bytes(content)

    def test_ac_build_13_root_pom_release_profile_and_ci_dry_run(self):
        tree = ET.parse(ROOT_POM)
        root = tree.getroot()
        profile = root.find("m:profiles/m:profile[m:id='release']", POM_NS)
        self.assertIsNotNone(profile, 'release profile missing in root pom.xml')

        plugins = {
            p.find('m:artifactId', POM_NS).text: p
            for p in profile.findall('m:build/m:plugins/m:plugin', POM_NS)
        }
        for required in (
            'maven-source-plugin',
            'maven-javadoc-plugin',
            'maven-gpg-plugin',
            'central-publishing-maven-plugin',
        ):
            self.assertIn(required, plugins, f'missing {required} in release profile')
            version = plugins[required].find('m:version', POM_NS)
            self.assertIsNotNone(version, f'{required} must declare a version')
            self.assertTrue((version.text or '').strip(), f'{required} version is empty')

        gpg_signer = plugins['maven-gpg-plugin'].find('m:configuration/m:signer', POM_NS)
        self.assertIsNotNone(gpg_signer)
        self.assertEqual('bc', gpg_signer.text)

        central_cfg = plugins['central-publishing-maven-plugin'].find('m:configuration', POM_NS)
        self.assertIsNotNone(central_cfg)
        self.assertEqual('central', central_cfg.find('m:publishingServerId', POM_NS).text)
        excludes = [e.text for e in central_cfg.findall('m:excludeArtifacts/m:excludeArtifact', POM_NS)]
        self.assertIn('topolith-contract-tests', excludes)
        self.assertIn('topolith-samples', excludes)
        self.assertIn('sample-gateway', excludes)

        ci_text = CI_YML.read_text()
        self.assertIn('release-dry-run:', ci_text)
        self.assertIn('-Prelease', ci_text)
        self.assertIn('check_release_bundle.py', ci_text)
        self.assertNotIn('-Drevision=0.1.0', ci_text)
        release_text = (CI_YML.parent / 'release.yml').read_text()
        self.assertIn('check_release_bundle.py target/central-publishing/central-bundle.zip '
                      '"${RELEASE_VERSION}"', release_text)
        self.assertNotIn('version="0.1.0"', release_text)

    def test_ac_build_37_release_publishes_automatically_and_waits_within_the_job_timeout(self):
        import http.server
        import inspect
        import threading
        import zipfile
        central_cfg = ET.parse(ROOT_POM).getroot().find(
            "m:profiles/m:profile[m:id='release']/m:build/m:plugins/m:plugin"
            "[m:artifactId='central-publishing-maven-plugin']/m:configuration", POM_NS)
        self.assertIsNotNone(central_cfg)
        import upload_release_bundle as uploader
        self.assertEqual('true', central_cfg.find('m:skipUpload', POM_NS).text)
        for key in ('autoPublish', 'waitUntil', 'waitMaxTime'):
            self.assertIsNone(central_cfg.find('m:' + key, POM_NS))
        self.assertEqual('required', central_cfg.find('m:checksums', POM_NS).text)  # D-303
        wait_seconds = uploader.WAIT_SECONDS
        self.assertEqual(7200, wait_seconds)
        self.assertEqual(wait_seconds, inspect.signature(uploader.publish).parameters['timeout'].default)
        timeout = re.search(r'timeout-minutes: (\d+)', RELEASE_YML.read_text())
        self.assertIsNotNone(timeout)
        self.assertGreater(int(timeout.group(1)) * 60, wait_seconds)

        seen = []
        states = [(201, b'12345678-1234-4234-8234-123456789abc'), (200, b'{"deploymentState":"VALIDATED"}'),
                  (200, b'{"deploymentState":"PUBLISHING"}'), (200, b'{"deploymentState":"PUBLISHED"}')]

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                seen.append(self.path)
                self.rfile.read(int(self.headers['Content-Length']))
                code, body = states.pop(0)
                self.send_response(code)
                self.end_headers()
                self.wfile.write(body)

        server = http.server.HTTPServer(('127.0.0.1', 0), Handler)
        self.addCleanup(server.server_close)
        with tempfile.TemporaryDirectory() as tmp:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            self.addCleanup(thread.join, 2)
            self.addCleanup(server.shutdown)
            root = Path(tmp) / 'stage'
            populate_valid_bundle(root)
            bundle = Path(tmp) / 'release.zip'
            with zipfile.ZipFile(bundle, 'w') as archive:
                for path in root.rglob('*'):
                    if path.is_file():
                        archive.write(path, path.relative_to(root))
            with patch.dict(os.environ, CENTRAL_USERNAME='user', CENTRAL_TOKEN='token'):
                uploader.publish(bundle, '0.1.0', f'http://127.0.0.1:{server.server_port}', 3, 0.01)
            self.assertIn('publishingType=AUTOMATIC', seen[0])
            self.assertEqual(0, len(states))
            self.assertEqual(4, len(seen))

    def test_ac_build_13_check_release_bundle_validates_coordinates_signatures_license_and_samples(self):
        checker = load_check_module()

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(0, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaisesRegex(ValueError, r'group directory io\.github\.rey5137 not found'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            asc = Path(tmp) / 'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0.jar.asc'
            asc.unlink()
            with self.assertRaisesRegex(ValueError, r'missing signature \(\.asc\)'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            javadoc = Path(tmp) / 'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0-javadoc.jar'
            javadoc.unlink()
            with self.assertRaisesRegex(ValueError, r'topolith-core-0\.1\.0-javadoc\.jar: missing artifact file'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            sha1 = Path(tmp) / 'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0.jar.sha1'
            sha1.unlink()
            with self.assertRaisesRegex(ValueError, r'missing checksum \.sha1 for topolith-core-0\.1\.0\.jar'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            sample_dir = Path(tmp) / 'io/github/rey5137/topolith-samples/0.1.0'
            sample_dir.mkdir(parents=True)
            with self.assertRaisesRegex(ValueError, r'unexpected or sample artifact staged: topolith-samples'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            pom = Path(tmp) / 'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0.pom'
            pom.write_text(make_fake_pom('io.github.rey5137', 'topolith-core', '${revision}'))
            with self.assertRaisesRegex(ValueError, r"expected version 0\.1\.0, got '\$\{revision\}'"):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp)
            pom = Path(tmp) / 'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0.pom'
            pom.write_text(make_fake_pom('io.github.rey5137', 'topolith-core', '0.1.0', license_name='MIT License'))
            with self.assertRaisesRegex(ValueError, r'license must be Apache-2\.0'):
                checker.check_bundle(tmp, '0.1.0')
            self.assertEqual(1, checker.main([tmp, '0.1.0']))

    def test_ac_build_14_release_workflow_and_changelog_0_1_0(self):
        workflow = RELEASE_YML.read_text()
        self.assertRegex(workflow, r"tags:\s*\n\s*-\s*['\"]?v\*['\"]?")
        self.assertIn('workflow_dispatch:', workflow)
        self.assertRegex(workflow, r'dry_run:\s*\n(?:\s+.*\n)*?\s+type:\s*boolean')
        self.assertRegex(workflow, r'dry_run:\s*\n(?:\s+.*\n)*?\s+default:\s*true')
        self.assertNotIn('pull_request', workflow)
        self.assertIn(
            "github.event_name == 'workflow_dispatch' && inputs.dry_run != true"
            " && !startsWith(github.ref, 'refs/tags/v')",
            workflow,
        )
        self.assertIn(r'^[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9.]+)?$', workflow)
        self.assertIn('git fetch origin main', workflow)
        self.assertIn('git merge-base --is-ancestor "$GITHUB_SHA" origin/main', workflow)
        self.assertIn('environment: maven-central', workflow)
        self.assertIn('CENTRAL_USERNAME: ${{ secrets.CENTRAL_USERNAME }}', workflow)
        self.assertIn('CENTRAL_TOKEN: ${{ secrets.CENTRAL_TOKEN }}', workflow)
        self.assertIn('MAVEN_GPG_KEY: ${{ secrets.GPG_PRIVATE_KEY }}', workflow)
        self.assertIn('MAVEN_GPG_PASSPHRASE: ${{ secrets.GPG_PASSPHRASE }}', workflow)
        self.assertIn('-Prelease', workflow)
        self.assertIn('deploy', workflow)
        self.assertIn('CHANGELOG.md', workflow)

        changelog = CHANGELOG.read_text()
        self.assertIn('## [Unreleased]', changelog)
        self.assertRegex(changelog, r'\n## \[0\.1\.0\] - \d{4}-\d{2}-\d{2}\n')
        release = changelog.partition('## [0.1.0]')[2].split('\n## ', 1)[0]
        for entry in ('### Added', '### Notes for adopters', '@Incubating', 'topolith-bom', '@TopolithMock(id ='):
            self.assertIn(entry, release)
        self.assertIn('[0.1.0]: https://github.com/rey5137/topolith/releases/tag/v0.1.0', changelog)

    def test_ac_build_31_bundle_check_defaults_to_the_live_pom_revision(self):
        checker = load_check_module()
        version = checker.release_version(ROOT_POM)
        other = '0.0.1' if version != '0.0.1' else '0.0.2'
        with tempfile.TemporaryDirectory() as tmp:
            populate_valid_bundle(tmp, version)
            checker.check_bundle(tmp)
            self.assertEqual(0, checker.main([tmp]))
            self.assertEqual(0, checker.main([tmp, version]))
            self.assertEqual(1, checker.main([tmp, other]))

    def test_ac_build_31_bundle_default_tracks_pom_revision(self):
        checker = load_check_module()
        with tempfile.TemporaryDirectory() as tmp:
            pom = Path(tmp) / 'pom.xml'
            pom.write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                '<properties><revision>9.8.7-SNAPSHOT</revision></properties></project>'
            )
            staging = Path(tmp) / 'staging'
            populate_valid_bundle(staging, '9.8.7')
            with patch.object(checker, 'ROOT_POM', pom):
                checker.check_bundle(staging)
                self.assertEqual(0, checker.main([str(staging)]))

    def test_ac_build_31_explicit_bundle_version_works_without_root_pom(self):
        checker = load_check_module()
        with tempfile.TemporaryDirectory() as tmp:
            standalone = Path(tmp) / CHECK_SCRIPT.name
            standalone.write_bytes(CHECK_SCRIPT.read_bytes())
            staging = Path(tmp) / 'staging'
            populate_valid_bundle(staging, '0.1.0')
            with patch.object(checker, 'ROOT_POM', Path(tmp) / 'missing.xml'):
                checker.check_bundle(staging, '0.1.0')
            result = subprocess.run(
                [sys.executable, str(standalone), str(staging), '0.1.0'],
                capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertIn('artifacts at 0.1.0 verified', result.stdout)

    def test_ac_build_31_changelog_covers_0_2_0_scope(self):
        changelog = CHANGELOG.read_text()
        self.assertRegex(changelog, r'(?m)^## \[0\.2\.0\] - (?:Unreleased|\d{4}-\d{2}-\d{2})$')
        release = changelog.partition('## [0.2.0]')[2].split('\n## ', 1)[0]
        for entry in ('topolith:report', 'test call recording', 'topology.yml', 'Kubernetes', 'Helm'):
            self.assertIn(entry, release)
        self.assertIn('[0.2.0]: https://github.com/rey5137/topolith/releases/tag/v0.2.0', changelog)

    def test_ac_build_34_changelog_covers_0_3_0_scope_and_limitations(self):
        changelog = CHANGELOG.read_text()
        unreleased, release_heading, release = changelog.partition('\n## [0.3.0]')
        self.assertTrue(release_heading)
        date, _, body = release.partition('\n')
        self.assertRegex(date, r'^ - (?:Unreleased|\d{4}-\d{2}-\d{2})$')
        staged = date == ' - Unreleased'
        if staged:
            _, heading, pending = unreleased.partition('\n## [Unreleased]\n')
            self.assertTrue(heading)
            self.assertEqual('', pending.strip())
        scope, heading, limitations = body.split('\n## ', 1)[0].partition('\n### Known limitations\n')
        self.assertTrue(heading)
        for entry in ('config/modules/', 'topolith:adopt', 'JSON and Markdown', 'apply', 'history SQL',
                      'TL0097', 'TL0098', 'TL0099', 'table ownership',
                      '`samples/legacy/inventory-service`', '`samples/legacy/inventory`'):
            self.assertIn(entry, scope)
        limitations = ' '.join(limitations.split())
        for entry in ('include/exclude filters', 'a clean compile followed by the adopt goal', 'absolute paths',
                      'Save the history SQL before moving legacy migration settings',
                      "into the runner's configuration or running `clean`",
                      'Liquibase payload', 'Filtered `includeAll`', 'other Liquibase payload types',
                      'parallel Maven', 'nested or defaulted placeholders',
                      'unwrap', 'SET SCHEMA', 'final `getConnection()`', 'evictConnection', 'D-292',
                      'concurrent baseline generation', 'ending at `;`', 'unreadable-name counts',
                      'I/O errors reading SQL sidecars', 'split class and resource roots', 'D-270',
                      'TL0094', 'spring.config.name', 'Q-36'):
            self.assertIn(entry, limitations)
        # Once 0.3.0 is dated, a later 0.3.x patch release may be the compare base (D-304).
        base = r'v0\.2\.0' if staged else r'v0\.3\.\d+'
        self.assertRegex(changelog, rf'\[Unreleased\]: https://github\.com/rey5137/topolith/compare/{base}\.\.\.HEAD')
        self.assertIn('[0.3.0]: https://github.com/rey5137/topolith/releases/tag/v0.3.0', changelog)

    def test_ac_build_35_release_gate_requires_exact_heading_with_valid_date(self):
        workflow = RELEASE_YML.read_text()
        step = workflow.split('- name: Validate tag version, main ancestry and changelog entry\n', 1)[1]
        gate = textwrap.dedent(step.split('run: |\n', 1)[1].split('\n      - name:', 1)[0])
        with tempfile.TemporaryDirectory() as tmp:
            changelog = Path(tmp) / 'CHANGELOG.md'
            for version, heading, expected in (
                ('0.1.0', '## [0.1.0] - 2026-12-03', 0),
                ('0.2.0', '## [0.2.0] - 2026-12-07', 0),
                ('0.3.0', '## [0.3.0] - 2028-02-29', 0),
                ('0.3.0', '## [0.3.0] - Unreleased', 1),
                ('0.3.0', '## [0.3.0] - 2026-02-29', 1),
                ('0.3.0', '## [0.3.0] - 2026-12-3', 1),
                ('0.3.0', '## [0.3.0] - 2026-12-03 extra', 1),
                ('0.3.0', '### [0.3.0] - 2026-12-03', 1),
                ('0.3.0', '## [0x3x0] - 2026-12-03', 1),
                ('0.3.0-RC1', '## [0.3.0] - 2026-12-03', 1),
                ('0.3.0-RC1', '## [0.3.0-RC1] - Unreleased', 1),
                ('0.3.0-RC1', '## [0.3.0-RC1] - 2026-12-03', 0),
            ):
                with self.subTest(version=version, heading=heading):
                    changelog.write_text(heading + '\n', encoding='utf-8')
                    # Run the workflow's shell step against the fixture without fetching from GitHub.
                    result = subprocess.run(
                        ['bash', '-e', '-c', 'git() { return 0; }\n' + gate], cwd=tmp,
                        env={**os.environ, 'GITHUB_REF_NAME': 'v' + version, 'GITHUB_SHA': 'test'},
                        capture_output=True, text=True, timeout=5,
                    )
                    self.assertEqual(result.returncode, expected, result.stderr)
                    if expected:
                        self.assertIn(f'## [{version}] - YYYY-MM-DD with a valid date', result.stderr)

    def test_ac_build_34_bundle_check_defaults_to_0_3_0(self):
        checker = load_check_module()
        with tempfile.TemporaryDirectory() as tmp:
            pom = Path(tmp) / 'pom.xml'
            pom.write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                '<properties><revision>0.3.0-SNAPSHOT</revision></properties></project>'
            )
            staging = Path(tmp) / 'staging'
            populate_valid_bundle(staging, '0.3.0')
            with patch.object(checker, 'ROOT_POM', pom):
                checker.check_bundle(staging)




class ReleaseUploadTest(unittest.TestCase):
    def test_ac_build_39_only_publish_can_upload_after_verification(self):
        workflow = RELEASE_YML.read_text()
        before, publish = workflow.split('      - name: Publish release bundle')
        path = 'target/central-publishing/central-bundle.zip "${RELEASE_VERSION}"'
        self.assertLess(before.index('Build and sign release bundle'), before.index('Verify release bundle'))
        self.assertIn('check_release_bundle.py ' + path, before.split('Verify release bundle')[1])
        self.assertIn('upload_release_bundle.py ' + path, publish)
        self.assertIn("if: startsWith(github.ref, 'refs/tags/v') && inputs.dry_run != true", publish)
        self.assertNotIn('      - ', publish)
        self.assertNotIn('CENTRAL_', before)
        self.assertNotIn('server-', workflow)
        self.assertEqual(1, workflow.count('upload_release_bundle.py'))
        self.assertEqual(1, workflow.count(' deploy'))
        ci = CI_YML.read_text().split('release-dry-run:')[1]
        self.assertIn('check_release_bundle.py ' + path, ci)
        for text in (ci, before):
            for forbidden in ('CENTRAL_', 'upload_release_bundle', 'skipUpload=false', 'publisher/upload'):
                self.assertNotIn(forbidden, text)

    def test_ac_build_39_zip_validation_and_publication(self):
        import http.server
        import threading
        import zipfile
        import upload_release_bundle as uploader

        requests = []
        answers = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                requests.append((self.path, self.headers, self.rfile.read(int(self.headers['Content-Length']))))
                code, body = answers.pop(0)
                self.send_response(code)
                self.end_headers()
                self.wfile.write(body)

        server = http.server.HTTPServer(('127.0.0.1', 0), Handler)
        self.addCleanup(server.server_close)
        with tempfile.TemporaryDirectory() as tmp:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            self.addCleanup(thread.join, 2)
            self.addCleanup(server.shutdown)
            root = Path(tmp) / 'stage'
            populate_valid_bundle(root)
            bundle = Path(tmp) / 'release.zip'

            def publish(timeout=3):
                with patch.dict(os.environ, CENTRAL_USERNAME='user', CENTRAL_TOKEN='token'):
                    uploader.publish(bundle, '0.1.0', f'http://127.0.0.1:{server.server_port}', timeout, 0.01)

            for extra in ('../escape', '/absolute', 'a\\b', 'stray', 'io/github/rey5137/topolith-core/0.2/foo',
                          'io/github/rey5137/topolith-core/0.1.0/extra.txt',
                          'io/github/rey5137/topolith-core/0.1.0/topolith-core-0.1.0.jar.asc.md5',
                          'io/github/rey5137/topolith-core/0.2.0/',
                          'io/github/rey5137/topolith-core/0.1.0/subdir/',
                          'io/github/rey5137/extra-empty/',
                          None):
                with zipfile.ZipFile(bundle, 'w') as archive:
                    for path in root.rglob('*'):
                        if path.is_file():
                            archive.write(path, path.relative_to(root))
                    if extra:
                        archive.writestr(extra, '' if extra.endswith('/') else 'bad')
                if extra:
                    with self.assertRaises(ValueError, msg=extra):
                        load_check_module().check_bundle(bundle, '0.1.0')
                    with self.assertRaises(ValueError, msg=extra):
                        publish()
                    self.assertEqual([], requests)

            for bad_env in ({'CENTRAL_USERNAME': '', 'CENTRAL_TOKEN': 'token'},
                            {'CENTRAL_USERNAME': '   ', 'CENTRAL_TOKEN': 'token'},
                            {'CENTRAL_USERNAME': 'user', 'CENTRAL_TOKEN': ''},
                            {'CENTRAL_USERNAME': 'user', 'CENTRAL_TOKEN': ' \t '}):
                with patch.dict(os.environ, bad_env):
                    with self.assertRaisesRegex(ValueError, 'CENTRAL_USERNAME|CENTRAL_TOKEN'):
                        uploader.publish(bundle, '0.1.0', f'http://127.0.0.1:{server.server_port}', 3, 0.01)
            self.assertEqual([], requests)

            timeouts = []
            real_conn = uploader.http.client.HTTPConnection

            def tracking_conn(host, timeout=None, **kwargs):
                timeouts.append(timeout)
                return real_conn(host, timeout=timeout, **kwargs)

            deployment = '12345678-1234-4234-8234-123456789abc'
            accepted = (201, deployment.encode())
            for code in (200, 408):
                with self.subTest(code=code):
                    answers.extend([(code, b'user token dXNlcjp0b2tlbg=='), (404, b'')])
                    with patch('sys.stdout', new_callable=io.StringIO) as output:
                        with self.assertRaisesRegex(RuntimeError, 'Central portal') as error:
                            publish()
                    for secret in ('user', 'token', 'dXNlcjp0b2tlbg=='):
                        self.assertNotIn(secret, output.getvalue() + str(error.exception))
                    self.assertEqual(1, len(requests))
                    self.assertIn('/upload?', requests[0][0])
                answers.clear()
                requests.clear()
                timeouts.clear()

            upper = b'{"deploymentId":"12345678-1234-4234-8234-123456789ABC","deploymentState":"PUBLISHED"}'
            answers.extend([accepted, (200, upper), (400, b'')])
            publish()
            self.assertEqual([(400, b'')], answers)
            answers.clear()
            requests.clear()

            other = b'{"deploymentId":"abcdef12-1234-4234-8234-123456789abc","deploymentState":"PUBLISHED"}'
            answers.extend([accepted, (200, other), (200, b'{"deploymentState":"PUBLISHED"}')])
            publish()
            self.assertFalse(answers)
            requests.clear()
            answers.extend([accepted, (408, b''), (429, b''), (503, b''), (200, b'not-json'), (200, b'{}'),
                            (200, b'{"deploymentState":"PUBLISHING"}'), (200, b'{"deploymentState":"PUBLISHED"}')])
            with patch.object(uploader.http.client, 'HTTPConnection', side_effect=tracking_conn):
                publish()
            self.assertEqual(600, timeouts[0])
            path, headers, body = requests[0]
            self.assertTrue(path.startswith('/api/v1/publisher/upload?name='))
            self.assertIn('&publishingType=AUTOMATIC', path)
            self.assertEqual('Bearer dXNlcjp0b2tlbg==', headers['Authorization'])
            self.assertIn(b'name="bundle"', body)
            self.assertIn(bundle.read_bytes(), body)
            self.assertEqual([f'/api/v1/publisher/status?id={deployment}'] * 7, [r[0] for r in requests[1:]])

            answers.append((400, b'bad bundle token user dXNlcjp0b2tlbg=='))
            with self.assertRaises(RuntimeError) as rejected:
                publish()
            self.assertIn('400', str(rejected.exception))
            self.assertIn('bad bundle', str(rejected.exception))
            self.assertNotIn('Central portal', str(rejected.exception))
            for secret in ('token', 'user', 'dXNlcjp0b2tlbg=='):
                self.assertNotIn(secret, str(rejected.exception))

            answers.extend([accepted, (404, b'not found')])
            with self.assertRaisesRegex(RuntimeError, '404'):
                publish()

            answers.extend([accepted, (200, b'{"deploymentState":"FAILED","errors":["invalid signature"]}')])
            with self.assertRaisesRegex(RuntimeError, 'invalid signature'):
                publish()
            answers.append((503, b''))
            with self.assertRaisesRegex(RuntimeError, 'Central portal'):
                publish()
            answers.extend([accepted] + [(503, b'')] * 50)
            with self.assertRaisesRegex(RuntimeError, 'Central portal'):
                publish(0.1)
            self.assertEqual(6, sum('/upload?' in r[0] for r in requests))


if __name__ == '__main__':
    unittest.main()
