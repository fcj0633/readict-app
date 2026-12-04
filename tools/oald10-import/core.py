"""Deterministic wire primitives shared by the offline builder and its validator."""
import hashlib
import json
import re
import unicodedata2 as ud
import uuid
from pathlib import Path

SCHEMA = 'readict-oald10-bundle-1'
PROVIDER = 'local-oald10'
NORMALIZATION = 'lexical-normalize-v1'
CONVERTER = 'oald10-import-1.0.2'
RULES = 'oald10-structure-v3'
MORPHOLOGY = 'lemminflect-0.2.3-corroborated-v1'
POLICY = 'oald10-policy-v1'
FILES = ['entries.jsonl', 'senses.jsonl', 'forms.jsonl', 'quality-report.json']
POS = {'noun','verb','adjective','adverb','pronoun','preposition','conjunction',
       'determiner','interjection','auxiliary','number','unknown'}
MAX_LINE = 512 * 1024
MAX_BUNDLE = 1024 ** 3

def check(ok, code):
    if not ok:
        raise ValueError(code)

def canonical(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':'), allow_nan=False)

def sha(value):
    return hashlib.sha256(value).hexdigest()

def hash_value(value):
    return sha(canonical(value).encode('utf-8'))

def identity(value):
    b = bytearray.fromhex(hash_value(value)[:32])
    b[6] = (b[6] & 15) | 128
    b[8] = (b[8] & 63) | 128
    return str(uuid.UUID(bytes=bytes(b)))

def file_hash(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as f:
        for b in iter(lambda: f.read(1024 * 1024), b''):
            h.update(b)
    return h.hexdigest()

def is_link(path):
    p=Path(path)
    # Python 3.10 is_symlink alone does not recognize every Windows junction.
    return p.is_symlink() or bool(getattr(p.lstat(),'st_file_attributes',0) & 0x400)

def output_outside_inputs(output, inputs):
    path=Path(output).resolve()
    for source in inputs:
        if source is not None:
            check(not path.is_relative_to(Path(source).resolve()),'OUTPUT_INSIDE_INPUT')

def _pairs(items):
    result = {}
    for key, value in items:
        check(key not in result, 'JSON_DUPLICATE_KEY')
        result[key] = value
    return result

def valid_unicode(value):
    if isinstance(value, str):
        check(not any(0xD800 <= ord(c) <= 0xDFFF for c in value), 'INVALID_UNICODE')
    elif isinstance(value, list):
        for child in value:
            valid_unicode(child)
    elif isinstance(value, dict):
        for k, child in value.items():
            valid_unicode(k)
            valid_unicode(child)

def parse(text):
    value = json.loads(text, object_pairs_hook=_pairs,
                       parse_constant=lambda _: check(False, 'JSON_NONFINITE'))
    valid_unicode(value)
    return value

def load(path):
    return parse(Path(path).read_text(encoding='utf-8'))

def save(path, value):
    p = Path(path)
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes((canonical(value) + '\n').encode('utf-8'))

def normalize(value):
    check(ud.unidata_version == '15.0.0', 'UNICODE_VERSION')
    check(isinstance(value, str), 'UNSUPPORTED_QUERY')
    check(not any(0xD800 <= ord(c) <= 0xDFFF for c in value), 'UNSUPPORTED_QUERY')
    check(len(value) <= 128 and len(value.encode('utf-8')) <= 512, 'UNSUPPORTED_QUERY')
    check(not any(ud.category(c) in {'Cc','Cf'} for c in value), 'UNSUPPORTED_QUERY')
    k = ud.normalize('NFKC', value).lower().replace('‘', "'").replace('’', "'")
    def allowed(c):
        return ud.category(c)[0] in 'LNM'
    start, end = 0, len(k)
    while start < end and not allowed(k[start]):
        start += 1
    while end > start and not allowed(k[end-1]):
        end -= 1
    k = k[start:end]
    parts = re.split("[-']", k)
    check(all(p and all(allowed(c) for c in p) for p in parts)
          and any(ud.category(c)[0] == 'L' for c in k), 'UNSUPPORTED_QUERY')
    return k

def maybe_key(value):
    try:
        return normalize(value)
    except ValueError:
        return None

def file_summary(path, name=None):
    p = Path(path)
    return {'name': name or p.name, 'sizeBytes': p.stat().st_size, 'sha256': file_hash(p)}

def file_tuple(files):
    return [[f['name'], f['sizeBytes'], f['sha256']] for f in files]

def dataset_tuple(source_hash, version):
    return [SCHEMA, source_hash, version, CONVERTER, NORMALIZATION, MORPHOLOGY, RULES]

def entry_tuple(dataset_id, locator):
    return ['oald10-entry-v1', dataset_id, locator['bank'], locator['row'], locator['ownerPath']]

def sense_tuple(entry_id, sense_path):
    return ['oald10-sense-v1', entry_id, sense_path]
