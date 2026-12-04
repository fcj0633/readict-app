"""OALD structured-content adapter, derived from R02; boundaries are explicit."""
import re
from core import maybe_key, hash_value

SENSES = {'oald-sense', 'oald-sense-single'}
ANCILLARY = {'oald-panel','oald-entry-tail','oald-note','oald-ex-en','oald-ex-zh',
             'oald-panel-ex-en','oald-panel-ex-zh','oald-gloss','oald-link-list'}
BOUNDARIES = SENSES | ANCILLARY
ZH = re.compile('[\u3400-\u9fff\U00020000-\U0003134f]')
POS_MAP = {'noun':'noun','verb':'verb','adj':'adjective','adv':'adverb','pron':'pronoun',
           'prep':'preposition','conj':'conjunction','det':'determiner','excl':'interjection',
           'def-article':'determiner','indef-article':'determiner','num':'number',
           'ordinal-num':'number','modal':'auxiliary','aux':'auxiliary','linking-v':'verb'}

def classes(node):
    return set(node.get('data', {}).get('class', '').split()) if isinstance(node, dict) else set()

def walk(node, path):
    if isinstance(node, list):
        for i, child in enumerate(node):
            yield from walk(child, path+'/'+str(i))
    elif isinstance(node, dict):
        yield path, node
        yield from walk(node.get('content'), path+'/content')

def text(node, excluded=frozenset()):
    if isinstance(node, str):
        return node
    if isinstance(node, list):
        return ''.join(text(n, excluded) for n in node)
    if isinstance(node, dict) and not classes(node) & excluded:
        return text(node.get('content'), excluded)
    return ''

def tidy(value):
    return re.sub(r'\s+', ' ', value).strip()

def pronunciations(owner):
    result=[]
    for value in values(owner, {'oald-pronunciation'}, SENSES|{'oald-entry-tail'}):
        match=re.fullmatch(r'(UK/US|UK|US):\s*(.+)',value)
        if match:
            for label in match[1].split('/'):
                result.append({'ipa':match[2],'accent':{'UK':'en-GB','US':'en-US'}[label]})
        else:
            result.append({'ipa':value,'accent':'unknown'})
    return result

def sense_nodes(node, path, phrase_owner=False):
    if isinstance(node,list):
        for i,child in enumerate(node):
            yield from sense_nodes(child,path+'/'+str(i),phrase_owner)
    elif isinstance(node,dict):
        if classes(node)&ANCILLARY:
            return
        phrase=bool(values(node.get('content'),{'oald-idiom-title','oald-phrasal-verb-title'})) if classes(node)&SENSES else False
        if classes(node)&SENSES and not phrase_owner:
            yield path,node
        yield from sense_nodes(node.get('content'),path+'/content',phrase_owner or phrase)

def select(node, wanted, stop=BOUNDARIES):
    """Return topmost matching nodes; never descend through an unrelated owner."""
    if isinstance(node, list):
        for child in node:
            yield from select(child, wanted, stop)
    elif isinstance(node, dict):
        c = classes(node)
        if c & wanted:
            yield node
        elif not c & stop:
            yield from select(node.get('content'), wanted, stop)

def values(node, wanted, stop=BOUNDARIES):
    return [v for n in select(node, wanted, stop)
            if (v := tidy(text(n, {'oald-translation-source'})))]

def notice(value):
    # Whole grammatical notices only. This is a content-role rule, not a word table.
    v = tidy(value).strip(' /')
    patterns = [
        r"[‘'\"]?([A-Za-z][A-Za-z'’ -]*?)[’'\"]?(?:\s*\d+)?\s*的?\s*(?:过去式|过去分词|现在分词|复数|第三人称单数|比较级|最高级)(?:(?:和|及|与)(?:过去式|过去分词|现在分词))*(?:形式)?[。.]?",
        r"(?:the )?(?:past tense|past participle|present participle|plural|comparative|superlative)(?: and (?:past participle|past tense))? (?:form )?of [‘'\"]?([A-Za-z][A-Za-z'’ -]*?)[’'\"]?(?:\s*\d+)?[.]?"
    ]
    for p in patterns:
        if m := re.fullmatch(p, v, re.I):
            return maybe_key(m[1].strip())
    return None

def contraction_notice(value):
    v = tidy(value)
    return bool(re.fullmatch(r'.+的(?:书面)?缩(?:略|写)(?:形式|式)?[。.]?', v)
                or re.fullmatch(r'(?:(?:a|the) )?(?:short|contracted) form of .+', v, re.I))

def project(row, bank, row_no, ordinal):
    head = row[0]
    key = maybe_key(head)
    raw_pos = ' '.join(p for p in row[2].split() if p in POS_MAP or p in
                       {'prefix','suffix','combining-form','inf-marker','short-form','abbr','noun/adj','symb','phrasal-v'})
    pos = POS_MAP.get(raw_pos, 'unknown')
    locator = {'bank':bank, 'row':row_no, 'ownerPath':'', 'sequence':row[6], 'recordHash':hash_value(row)}
    owners = []
    edges = []
    diagnostics = []
    def issue(code, path):
        diagnostics.append({'code':code, 'bank':bank, 'row':row_no, 'path':path})
    if set(row[2].split()) & {'prefix','suffix','combining-form'}:
        issue('AFFIX_ENTRY_EXCLUDED', '')
        return [], [], diagnostics
    if key is None:
        issue('UNSUPPORTED_HEADWORD', '')
    for index, root in enumerate(row[5]):
        path = '/definitions/'+str(index)
        if isinstance(root, list) and len(root) >= 2 and isinstance(root[0], str):
            target = maybe_key(root[0])
            if key and target:
                edges.append({'surfaceKey':key, 'targetKey':target, 'pos':pos,
                              'kind':'SOURCE_NAVIGATION', 'path':path, 'locator':locator})
            else:
                issue('UNSUPPORTED_NAVIGATION_TARGET', path)
            continue
        if not isinstance(root, dict) or root.get('type') != 'structured-content':
            issue('UNSUPPORTED_DEFINITION', path)
            continue
        content = root.get('content')
        # In this converter each structured definition is one owner. Future explicit
        # owners are handled only when their boundary is unambiguous.
        explicit = [(p,n) for p,n in walk(content,path+'/content') if 'oald-entry' in classes(n)]
        roots = explicit or [(path,root)]
        for owner_path, owner in roots:
            senses = []
            for sense_path, node in sense_nodes(owner.get('content'), owner_path+'/content'):
                body = node.get('content')
                if values(body, {'oald-idiom-title','oald-phrasal-verb-title'}):
                    issue('PHRASE_SENSE_EXCLUDED', sense_path)
                    continue
                zh = values(body, {'oald-chn'})
                en = values(body, {'oald-eng'})
                if not en:
                    en = values(body, {'oald-head-main'})
                # Some unnumbered header definitions use an unclassed zh span.
                if not zh:
                    for header in select(body, {'oald-sense-header','oald-sense-header-numbered'}):
                        children = header.get('content', [])
                        for child in children if isinstance(children, list) else []:
                            if isinstance(child, dict) and child.get('lang') == 'zh' and not classes(child):
                                value = tidy(text(child))
                                if value:
                                    zh.append(value)
                chinese = '\n'.join(v for v in zh if ZH.search(v))
                english = '\n'.join(en)
                notices = [notice(v) for v in [chinese,english] if v]
                if any(notices) or any(contraction_notice(v) for v in [chinese,english] if v):
                    issue('FORM_NOTICE_EXCLUDED', sense_path)
                    if key:
                        for target in sorted(set(t for t in notices if t)):
                            edges.append({'surfaceKey':key,'targetKey':target,'pos':pos,
                                          'kind':'SOURCE_FORM_NOTICE','path':sense_path,'locator':locator})
                    continue
                if not chinese:
                    issue('NO_INDEPENDENT_CHINESE', sense_path)
                    continue
                sources = [tidy(text(n)) for n in select(body, {'oald-translation-source'})]
                examples = []
                for example in select(body, {'oald-ex-en'}):
                    value = tidy(text(example))
                    if value:
                        examples.append(value)
                senses.append({'pos':pos,'rawPos':raw_pos,'zh':chinese,'definitionEn':english or None,
                               'examples':examples,
                               'labels':values(body, {'oald-tag-grammar','oald-tag-grammar-long','oald-tag-topic','oald-tag-domain','oald-label'}),
                               'translationSources':sources or ['UNKNOWN'],
                               'sourceLocator':{'sensePath':sense_path}})
            if key and senses:
                loc = dict(locator, ownerPath=owner_path)
                phonetics = pronunciations(owner.get('content'))
                owners.append({'headword':head,'lemmaKey':key,'sourceOrdinal':ordinal,
                               'sectionOrder':len(owners),'componentOrder':0,'lemmaMethod':'SOURCE_HEADWORD',
                               'phonetics':phonetics,'sourceLocator':loc,'senses':senses})
            for form_path, node in walk(owner.get('content'), owner_path+'/content'):
                if 'oald-verb-word' not in classes(node) or not key:
                    continue
                for word in re.split(r'[,;/]|\s+or\s+', tidy(text(node))):
                    if surface := maybe_key(word.strip()):
                        edges.append({'surfaceKey':surface,'targetKey':key,'pos':'verb',
                                      'kind':'SOURCE_INFLECTION','path':form_path,'locator':locator})
            if key and pos=='noun':
                top_variants={id(n) for n in select(owner.get('content'),{'oald-variant'},BOUNDARIES)}
                for form_path,node in walk(owner.get('content'),owner_path+'/content'):
                    if id(node) not in top_variants:continue
                    value=tidy(text(node))
                    # Only an explicitly labelled, single plural. No guessing from
                    # spelling or arbitrary links; complex/multiple variants stay diagnostic.
                    match=re.fullmatch(r"\(plural\s+([A-Za-z][A-Za-z'’-]*)(?:\s+/[^/]+/)*\s*\)",value)
                    if match and (surface:=maybe_key(match[1])):
                        edges.append({'surfaceKey':surface,'targetKey':key,'pos':'noun',
                                      'kind':'SOURCE_NOUN_PLURAL','path':form_path,'locator':locator})
                    elif value.startswith('(plural '):
                        issue('COMPLEX_PLURAL_VARIANT_NOT_EXTRACTED',form_path)
    return owners, edges, diagnostics
