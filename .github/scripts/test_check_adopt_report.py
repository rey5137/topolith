import re
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


SCRIPT = Path(__file__).with_name('check_adopt_report.py')
ROOT = SCRIPT.resolve().parents[2]
EXPECTED = ROOT / 'samples/legacy/inventory-service/src/test/adopt-expected'


class LegacyAdoptWorkflowTest(unittest.TestCase):
    def test_ac_adopt_24_ci_compares_history_generated_by_apply(self):
        workflow = (ROOT / '.github/workflows/ci.yml').read_text()
        job = re.search(r'^  legacy-adopt:\n(.*?)(?=^  [\w-]+:|\Z)', workflow, re.M | re.S)
        self.assertIsNotNone(job)
        report_check, history_step, history_check = job.group(1).partition(
            '- name: Compare generated inventory history SQL')
        self.assertTrue(history_step, 'missing generated-history SQL comparison')
        self.assertIn('fetch-depth: 0', report_check)
        self.assertIn('python3 .github/scripts/check_adopt_report.py', report_check)
        self.assertIn('scratch="$(mktemp -d)"', history_check)
        self.assertIn('legacy=samples/legacy/inventory-service', history_check)
        self.assertIn('-f "$scratch/$legacy/pom.xml" compile', history_check)
        self.assertIn('topolith-maven-plugin:${version}:adopt', history_check)
        self.assertIn('-Dtopolith.module=inventory -Dtopolith.adopt.apply=true', history_check)
        self.assertRegex(history_check, r'diff -u samples/legacy/inventory/inventory-history\.sql \\\n'
                                        r'\s+"\$scratch/\$legacy/target/topolith/adopt/inventory-history\.sql"')


class CheckAdoptReportTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.actual = Path(temporary.name) / 'actual'
        shutil.copytree(EXPECTED, self.actual)
        for extension, placeholder in (('json', '"${count}"'), ('md', '${count}')):
            path = self.actual / f'inventory.{extension}'
            report = path.read_text(encoding='utf-8')
            path.write_text(report.replace(placeholder, '0'), encoding='utf-8')

    def check(self):
        return subprocess.run(
            [sys.executable, str(SCRIPT), str(self.actual), str(EXPECTED), 'inventory'],
            capture_output=True, text=True, timeout=5,
        )

    def test_ac_adopt_22_equal_reports_pass(self):
        result = self.check()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_ac_adopt_22_generated_count_placeholders_fail(self):
        for extension, template in (('json', '"{}": {}'), ('md', '| {} | {} |')):
            path = self.actual / f'inventory.{extension}'
            report = path.read_text(encoding='utf-8')
            placeholder = '"${count}"' if extension == 'json' else '${count}'
            for fields in (('classes',), ('resources',), ('classes', 'resources')):
                with self.subTest(extension=extension, fields=fields):
                    altered = report
                    for field in fields:
                        numeric = template.format(field, '0')
                        self.assertIn(numeric, altered)
                        altered = altered.replace(numeric, template.format(field, placeholder), 1)
                    path.write_text(altered, encoding='utf-8')
                    result = self.check()
                    path.write_text(report, encoding='utf-8')
                    self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                    self.assertIn(f'{path.name}: generated report requires', result.stdout)

    def test_ac_adopt_22_changed_step_status_fails_with_diff(self):
        for extension, old, new in (
            ('json', '"status": "TODO"', '"status": "DONE"'),
            ('md', '| status | TODO |', '| status | DONE |'),
        ):
            with self.subTest(extension=extension):
                path = self.actual / f'inventory.{extension}'
                report = path.read_text(encoding='utf-8')
                self.assertIn(old, report)
                path.write_text(report.replace(old, new, 1), encoding='utf-8')
                result = self.check()
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn(f'+++ {path}', result.stdout)
                self.assertIn('@@', result.stdout)
                self.assertTrue(any(line.startswith('+') and new in line for line in result.stdout.splitlines()))
                path.write_text(report, encoding='utf-8')

    def test_ac_adopt_22_only_class_and_resource_counts_are_normalized(self):
        for extension, pattern in (
            ('json', r'("(?:classes|resources)": )\d+'),
            ('md', r'(\| (?:classes|resources) \| )\d+(?= \|)'),
        ):
            path = self.actual / f'inventory.{extension}'
            updated, count = re.subn(pattern, r'\g<1>9001', path.read_text(encoding='utf-8'))
            self.assertEqual(count, 2)
            path.write_text(updated, encoding='utf-8')
        result = self.check()
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

        for extension, pattern in (
            ('json', r'("migrations": )\d+'),
            ('md', r'(\| migrations \| )\d+'),
        ):
            with self.subTest(extension=extension):
                path = self.actual / f'inventory.{extension}'
                report = path.read_text(encoding='utf-8')
                updated, count = re.subn(pattern, r'\g<1>9001', report)
                self.assertEqual(count, 1)
                path.write_text(updated, encoding='utf-8')
                result = self.check()
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn(f'+++ {path}', result.stdout)
                path.write_text(report, encoding='utf-8')

    def test_ac_adopt_22_diff_marks_missing_final_newline(self):
        path = self.actual / 'inventory.json'
        report = path.read_bytes()
        self.assertTrue(report.endswith(b'\n'))
        path.write_bytes(report[:-1])
        result = self.check()
        self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
        self.assertIn('+}\n\\ No newline at end of file\n', result.stdout)

    def test_ac_adopt_22_missing_file_fails(self):
        for extension in ('json', 'md'):
            with self.subTest(extension=extension):
                path = self.actual / f'inventory.{extension}'
                path.unlink()
                result = self.check()
                self.assertEqual(result.returncode, 1, result.stdout + result.stderr)
                self.assertIn(str(path), result.stdout)
                shutil.copyfile(EXPECTED / path.name, path)
