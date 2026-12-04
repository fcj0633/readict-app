"""Read-only Yomitan format 3 input; no archive extraction or MDX conversion."""
import re
from pathlib import Path
from core import check, load, file_summary, file_tuple, hash_value, is_link

def inventory(directory):
    root = Path(directory).absolute()
    check(root.is_dir() and not is_link(root), 'INPUT_DIRECTORY')
    # Reject links even among unused resources; never follow them.
    check(not any(is_link(p) for p in root.rglob('*')), 'INPUT_SYMLINK')
    banks = []
    used = []
    for p in root.iterdir():
        if p.name.startswith('term_bank_'):
            m = re.fullmatch(r'term_bank_([1-9][0-9]*)\.json', p.name)
            check(m and p.is_file(), 'BANK_NAME')
            banks.append((int(m[1]), p))
        if p.name == 'index.json' or re.fullmatch(r'(?:tag|term_meta)_bank_[1-9][0-9]*\.json', p.name):
            used.append(p)
    banks.sort()
    check(banks and [n for n, _ in banks] == list(range(1, len(banks)+1)), 'BANK_SEQUENCE')
    check(len(banks) <= 1000, 'BANK_COUNT_BUDGET')
    meta = load(root/'index.json')
    check(isinstance(meta, dict) and type(meta.get('format')) is int and meta['format'] == 3, 'YOMITAN_FORMAT')
    paths = sorted(used + [p for _, p in banks], key=lambda p: p.name.encode('utf-8'))
    check(all(p.is_file() and p.stat().st_size <= 128*1024*1024 for p in paths), 'INPUT_FILE_BUDGET')
    files = [file_summary(p) for p in paths]
    check(sum(f['sizeBytes'] for f in files) <= 1024**3, 'INPUT_BUDGET')
    bank_rows={}
    for _,p in banks:
        data=load(p)
        check(isinstance(data,list) and len(data)<=100000,'BANK_ROWS')
        bank_rows[p.name]=len(data)
        del data
    return {'files': files, 'sourceHash': hash_value(file_tuple(files)),
            'packageRevision': meta.get('revision'), 'packageMetadata': meta,
            'versionStatus': 'PACKAGE_DECLARATION', 'bankCount': len(banks),'bankRows':bank_rows}

def rows(directory, manifest):
    root = Path(directory)
    ordinal = 0
    for bank in sorted((f for f in manifest['files'] if f['name'].startswith('term_bank_')),
                       key=lambda f: int(f['name'][10:-5])):
        data = load(root/bank['name'])
        check(isinstance(data, list) and len(data) <= 100000, 'BANK_ROWS')
        for row_no, row in enumerate(data):
            check(isinstance(row, list) and len(row) == 8 and isinstance(row[0], str)
                  and isinstance(row[2], str) and isinstance(row[5], list)
                  and type(row[6]) is int, f'SOURCE_ROW:{bank["name"]}:{row_no}')
            yield ordinal, bank['name'], row_no, row
            ordinal += 1
        del data
