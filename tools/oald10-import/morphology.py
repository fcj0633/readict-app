"""Pinned resource enumeration, public dictionary-only candidate APIs; never OOV."""
import gzip
import importlib.metadata
from pathlib import Path
from core import check, load, file_hash, maybe_key

UPOS = {'NOUN':'noun','VERB':'verb','AUX':'auxiliary','ADJ':'adjective','ADV':'adverb'}
INFLECTION_TAGS = {'noun':{'NNS','NNPS'},'verb':{'VBD','VBN','VBG','VBZ'},
                   'auxiliary':{'VBD','VBN','VBG','VBZ'},'adjective':{'JJR','JJS'},'adverb':{'RBR','RBS'}}

def resources():
    import lemminflect.config as config
    names = ['lemma_lu_fn','lemma_overrides_fn','inflection_lu_fn','infl_overrides_fn']
    return [Path(getattr(config, name)) for name in names]

def verify_resources():
    check(importlib.metadata.version('lemminflect') == '0.2.3', 'MORPHOLOGY_VERSION')
    check(importlib.metadata.version('numpy') == '2.2.6', 'NUMPY_VERSION')
    expected = load(Path(__file__).parent/'resource-lock.json')
    actual = {p.name:file_hash(p) for p in resources()}
    check(actual == expected['resources'], 'MORPHOLOGY_RESOURCE_HASH')
    return expected

def surfaces():
    verify_resources()
    base, overrides, _, _ = resources()
    result = set()
    with gzip.open(base, 'rt', encoding='utf-8') as f:
        for line in f:
            parts = line.rstrip('\n').split(',')
            check(len(parts) == 3 and all(parts), 'LEMMA_RESOURCE_FORMAT')
            result.add(parts[0])
    for line in overrides.read_text(encoding='utf-8').splitlines():
        if not line or line.startswith('#'):
            continue
        parts = line.split(',')
        check(len(parts) == 3 and all(parts), 'OVERRIDE_RESOURCE_FORMAT')
        result.add(parts[0])
    return result

def reverse_candidates():
    from lemminflect import getAllLemmas
    for surface in sorted(surfaces()):
        key = maybe_key(surface)
        if not key:
            continue
        # Normalize case like the actual normalized runtime query, including proper nouns.
        for pos, lemmas in sorted(getAllLemmas(key).items()):
            if pos not in UPOS:
                continue
            for lemma in lemmas:
                if target := maybe_key(lemma):
                    if target != key:
                        yield key, target, UPOS[pos]

def forward_pairs(heads):
    from lemminflect import getAllInflections
    pairs = set()
    for head in sorted(heads):
        for tag, forms in getAllInflections(head).items():
            for surface in forms:
                if (key := maybe_key(surface)) and key != head:
                    pairs.add((key,head))
    return pairs

def forward_evidence(heads):
    """Only non-base inflection tags corroborate an identity, not lexical variants."""
    from lemminflect import getAllInflections
    result={}
    for head in sorted(heads):
        for tag,forms in getAllInflections(head).items():
            for pos,tags in INFLECTION_TAGS.items():
                if tag not in tags:continue
                for form in forms:
                    surface=maybe_key(form)
                    if surface and surface!=head:
                        result.setdefault((surface,head,pos),set()).add(tag)
    return result
