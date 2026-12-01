import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
NS = {'m': 'http://maven.apache.org/POM/4.0.0'}


class NativeTest(unittest.TestCase):
    def test_ac_aot_15_ci_runs_scoped_jvm_and_native_contracts(self):
        workflow = (ROOT / '.github/workflows/ci.yml').read_text()
        jobs = dict(re.findall(r'^  ([a-z-]+):\n(.*?)(?=^  [a-z-]+:|\Z)',
                               workflow.split('\njobs:', 1)[1], re.M | re.S))
        self.assertTrue({'aot-jvm', 'native'} <= jobs.keys(), 'missing AOT/native CI jobs')
        for name, profile in (('aot-jvm', 'aot'), ('native', 'aot,native')):
            with self.subTest(job=name):
                self.assertIn(name, jobs, f'missing {name} CI job')
                job = jobs[name]
                self.assertIn('runs-on: ubuntu-latest', job)
                self.assertIn('timeout-minutes: 45', job)
                self.assertIn('fetch-depth: 0', job)
                command = ' '.join(job.split())
                self.assertIn(f'-pl samples/hosts/monolith -am -P{profile} clean verify', command)
                self.assertIn('-Dtest=MonolithPaymentTest', command)
                self.assertIn('-Dsurefire.timeout=300', command)
        self.assertIn('distribution: temurin', jobs['aot-jvm'])
        self.assertIn('java-version: 21', jobs['aot-jvm'])
        self.assertRegex(jobs['native'], r'graalvm/setup-graalvm@v\d+\.\d+\.\d+')
        self.assertIn('distribution: graalvm-community', jobs['native'])
        self.assertIn("java-version: '25'", jobs['native'])
        self.assertIn('16 GB', workflow)

    def test_ac_aot_15_profiles_generate_aot_and_build_both_native_images(self):
        pom = ET.parse(ROOT / 'samples/hosts/monolith/pom.xml').getroot()
        profiles = {p.findtext('m:id', namespaces=NS): p for p in pom.findall('m:profiles/m:profile', NS)}
        for name in ('aot', 'native'):
            self.assertIn(name, profiles, f'missing opt-in {name} profile')
            self.assertIsNone(profiles[name].find('m:activation/m:activeByDefault', NS))
        aot = profiles['aot']
        goals = [g.text for g in aot.findall('.//m:goal', NS)]
        self.assertIn('process-aot', goals)
        self.assertIn('process-test-aot', goals)
        self.assertEqual('true', aot.findtext('.//m:spring.aot.enabled', namespaces=NS))
        self.assertEqual(['**/MonolithPaymentTest.java'],
                         [t.text for t in aot.findall('.//m:testInclude', NS)])
        native = profiles['native']
        self.assertEqual('io.github.rey5137.topolith.samples.hosts.monolith.MonolithApplication',
                         native.findtext('.//m:mainClass', namespaces=NS))
        goals = [g.text for g in native.findall('.//m:goal', NS)]
        self.assertIn('compile-no-fork', goals)
        self.assertIn('test', goals)
        self.assertIn('-J-Xmx4500m', [a.text for a in native.findall('.//m:buildArg', NS)])
        self.assertRegex(pom.findtext('m:properties/m:native-maven-plugin.version', namespaces=NS),
                         r'^\d+\.\d+\.\d+$')

    def test_ac_build_24_native_guide_covers_builds_topology_hints_and_restrictions(self):
        page = ROOT / 'docs/site/docs/native.md'
        self.assertTrue(page.is_file(), 'missing AOT/native build guide')
        guide = page.read_text()
        for term in ('-Paot clean verify', '-Paot,native clean verify', 'spring.aot.enabled=true',
                     'recorded topology', 'provides', 'Runtime hints', 'topolith:verify',
                     'spring.cloud.refresh.enabled=false', 'eager-load', 'TL0063', 'TL0064', 'TL0065', 'TL0066'):
            self.assertIn(term, guide, term)
        roadmap = (ROOT / 'docs/site/docs/roadmap.md').read_text()
        for term in ('ContractTransactionBoundary', 'CGLIB', 'owner', 'refresh', 'service ids', 'Gradle'):
            self.assertIn(term, roadmap, term)
        self.assertIn('native.md', (ROOT / 'docs/site/mkdocs.yml').read_text())

    def test_ac_build_25_unreleased_changelog_covers_m10_without_a_release_tag(self):
        changelog = (ROOT / 'CHANGELOG.md').read_text()
        self.assertNotIn('## [0.1.0]', changelog)
        unreleased = changelog.split('## [Unreleased]', 1)[1].split('\n## [', 1)[0]
        for term in ('Planned as 0.1.0', 'AOT and native builds', 'topolith:verify', 'TL0063', 'TL0066'):
            self.assertIn(term, unreleased)


if __name__ == '__main__':
    unittest.main()
