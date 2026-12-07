import re
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GUIDE = ROOT / 'docs/site/docs/guide/getting-started.md'
SCRIPT = ROOT / '.github/scripts/getting_started.sh'


def guide_commands(guide):
    section = re.search(r'^## 5\. .*?\n(.*?)(?=^## 6\.)', guide, re.MULTILINE | re.DOTALL)
    if not section:
        raise AssertionError('Getting-started section 5 not found')
    blocks = re.findall(r'^```bash\s*\n(.*?)^```', section.group(1), re.MULTILINE | re.DOTALL)
    commands = [command for block in blocks for command in
                re.findall(r'^(?:\./mvnw|docker run|curl --fail)(?:[^\\\n]|\\\n)+', block, re.MULTILINE)]
    if not commands:
        raise AssertionError('No runnable commands found in section 5 bash blocks')
    return commands


def check_commands(guide, script):
    for command in guide_commands(guide):
        if command not in script:
            raise AssertionError(f'Missing guide command: {command}')


class GettingStartedTest(unittest.TestCase):
    def test_guide_commands_match_script(self):
        guide = GUIDE.read_text()
        script = SCRIPT.read_text()
        check_commands(guide, script)
        with self.assertRaisesRegex(AssertionError, 'Missing guide command'):
            check_commands(guide.replace('./mvnw -q install -DskipTests', './mvnw -q install -Dchanged'), script)

    def test_ac_evt_17_kafka_command_must_match_script(self):
        guide = GUIDE.read_text()
        self.assertIn('docker run --rm -d -p 9092:9092 apache/kafka:3.9.1', guide_commands(guide))
        with self.assertRaisesRegex(AssertionError, 'Missing guide command: docker run'):
            check_commands(guide.replace('apache/kafka:3.9.1', 'apache/kafka:missing'), SCRIPT.read_text())

    def test_empty_section_fails(self):
        with self.assertRaisesRegex(AssertionError, 'No runnable commands'):
            guide_commands('## 5. Running\n```bash\necho hello\n```\n## 6. Testing\n')

    def test_monolith_order_is_checked_before_stopping_the_host(self):
        script = SCRIPT.read_text()
        check = script[script.index('wait_up "${pids[1]}"'):script.index('wait_down http://localhost:8080/')]
        with self.assertRaisesRegex(AssertionError, 'Missing guide command: curl --fail'):
            check_commands(GUIDE.read_text().replace('order-42', 'a-different-order'), script)
        setup = ('curl_status="$1"; pids=(0 1); wait_up() { :; }; stop_group() { echo stop; }; '
                 'curl() { [[ "$1" == --fail ]]; echo order; return "$curl_status"; };\n')
        for curl_status, expected in ((0, ['order', 'stop']), (22, ['order'])):
            result = subprocess.run(
                ['bash', '-ec', setup + check, 'monolith', str(curl_status)],
                capture_output=True, text=True, timeout=5)
            self.assertEqual(curl_status, result.returncode, result.stderr)
            self.assertEqual(expected, result.stdout.splitlines())

    def run_readiness(self, docker, timeout=5):
        script = SCRIPT.read_text()
        readiness = script[script.index('wait_kafka() {'):script.index('stop_group() {')]
        with tempfile.TemporaryDirectory() as logs:
            result = subprocess.run(
                ['bash', '-c', 'set -m; kafka_id=test; kafka_probe=""; logs="$1"; '
                 + docker + '\n' + readiness + '\nwait_kafka "$2"', 'readiness', logs, str(timeout)],
                capture_output=True, text=True, timeout=10)
        return result

    def test_kafka_readiness_retries_until_broker_responds(self):
        result = self.run_readiness(
            'docker() { if [[ -f "$logs/attempt" ]]; then return 0; fi; '
            'touch "$logs/attempt"; return 1; }')
        self.assertEqual(0, result.returncode, result.stderr)

    def test_kafka_readiness_fails_when_broker_stays_unavailable(self):
        result = self.run_readiness('docker() { return 1; }', timeout=1)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Timed out waiting for Kafka', result.stderr)

    def test_kafka_readiness_bounds_a_hung_probe(self):
        result = self.run_readiness('docker() { sleep 30; }', timeout=1)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Timed out waiting for Kafka', result.stderr)


if __name__ == '__main__':
    unittest.main()
