import importlib.util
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
        self.assertIn('check_release_bundle.py target/central-staging "${RELEASE_VERSION}"', release_text)
        self.assertNotIn('version="0.1.0"', release_text)

    def test_ac_build_37_release_publishes_automatically_and_waits_within_the_job_timeout(self):
        central_cfg = ET.parse(ROOT_POM).getroot().find(
            "m:profiles/m:profile[m:id='release']/m:build/m:plugins/m:plugin"
            "[m:artifactId='central-publishing-maven-plugin']/m:configuration", POM_NS)
        self.assertIsNotNone(central_cfg)
        self.assertEqual('true', central_cfg.find('m:autoPublish', POM_NS).text)
        self.assertEqual('published', central_cfg.find('m:waitUntil', POM_NS).text)
        self.assertEqual('required', central_cfg.find('m:checksums', POM_NS).text)  # D-303
        wait_seconds = int(central_cfg.find('m:waitMaxTime', POM_NS).text)
        timeout = re.search(r'timeout-minutes: (\d+)', RELEASE_YML.read_text())
        self.assertIsNotNone(timeout)
        self.assertGreater(int(timeout.group(1)) * 60, wait_seconds)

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
        self.assertIn('server-id: central', workflow)
        self.assertIn('environment: maven-central', workflow)
        self.assertIn('server-username: CENTRAL_USERNAME', workflow)
        self.assertIn('server-password: CENTRAL_TOKEN', workflow)
        self.assertIn('CENTRAL_USERNAME: ${{ secrets.CENTRAL_USERNAME }}', workflow)
        self.assertIn('CENTRAL_TOKEN: ${{ secrets.CENTRAL_TOKEN }}', workflow)
        self.assertIn('MAVEN_GPG_KEY: ${{ secrets.GPG_PRIVATE_KEY }}', workflow)
        self.assertIn('MAVEN_GPG_PASSPHRASE: ${{ secrets.GPG_PASSPHRASE }}', workflow)
        self.assertIn('-Prelease', workflow)
        self.assertIn('deploy', workflow)
        self.assertIn('-DskipUpload=true', workflow)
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


if __name__ == '__main__':
    unittest.main()
