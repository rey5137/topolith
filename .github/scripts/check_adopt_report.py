#!/usr/bin/env python3
"""Compare both adoption reports with the checked-in expectations."""
import argparse
import difflib
import re
from pathlib import Path


def normalize_counts(report, extension):
    if extension == 'json':
        normalized, count = re.subn(
            r'^(  "inputs": \{"classes": )[0-9]+(, "resources": )[0-9]+(?=,)',
            r'\g<1>"${count}"\g<2>"${count}"', report, count=1, flags=re.MULTILINE,
        )
        if count != 1:
            raise ValueError('generated report requires numeric inputs.classes and inputs.resources counts')
        return normalized
    before, heading, after = report.partition('| Input | Value |\n')
    table, separator, rest = after.partition('\n\n')
    for field in ('classes', 'resources'):
        table, count = re.subn(rf'^(\| {field} \| )[0-9]+(?= \|$)',
                               r'\g<1>${count}', table, flags=re.MULTILINE)
        if count != 1:
            raise ValueError(f'generated report requires one numeric {field} count in the input table')
    return before + heading + table + separator + rest


def check_report(actual_dir, expected_dir, module_id):
    matched = True
    for extension in ('json', 'md'):
        filename = f'{module_id}.{extension}'
        actual_path = actual_dir / filename
        expected_path = expected_dir / filename
        try:
            with expected_path.open(encoding='utf-8', newline='') as expected_file:
                expected = expected_file.read()
            with actual_path.open(encoding='utf-8', newline='') as actual_file:
                actual = normalize_counts(actual_file.read(), extension)
        except (OSError, ValueError) as error:
            print(f'{filename}: {error}')
            matched = False
            continue
        if expected != actual:
            matched = False
            diff = difflib.unified_diff(
                expected.splitlines(keepends=True), actual.splitlines(keepends=True),
                fromfile=str(expected_path), tofile=str(actual_path),
            )
            for line in diff:
                print(line, end='' if line.endswith('\n') else '\n')
                if not line.endswith('\n'):
                    print(r'\ No newline at end of file')
    if matched:
        print(f'Adoption reports match for {module_id}.')
    return 0 if matched else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('actual_dir', type=Path)
    parser.add_argument('expected_dir', type=Path)
    parser.add_argument('module_id')
    args = parser.parse_args()
    return check_report(args.actual_dir, args.expected_dir, args.module_id)


if __name__ == '__main__':
    raise SystemExit(main())
