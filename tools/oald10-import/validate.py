"""Independent of adapter/build logic: validate the released wire contract."""
import collections
import re
from pathlib import Path
from adapter import ZH
from core import *

def fields(obj, names):
    check(isinstance(obj, dict) and set(obj) == set(names.split()), 'FIELDS')

def string(v, maximum, empty=False):
    check(isinstance(v,str) and (empty or len(v)>0) and len(v)<=maximum, 'STRING_LENGTH')
    return v

def number(v):
    check(type(v) is int and 0 <= v <= 2**31-1, 'INTEGER')
    return v

def digest(v):
    check(isinstance(v,str) and re.fullmatch('[0-9a-f]{64}',v), 'SHA256')

def source_locator(v):
    fields(v,'bank row ownerPath sequence recordHash')
    check(re.fullmatch(r'term_bank_[1-9][0-9]*\.json',string(v['bank'],80)), 'LOCATOR_BANK')
    number(v['row']); number(v['sequence'])
    string(v['ownerPath'],1024,True); digest(v['recordHash'])

def array_strings(value, maximum=65535):
    check(isinstance(value,list), 'ARRAY')
    for item in value:
        string(item,maximum)

def jsonl(path):
    with Path(path).open('rb') as f:
        while raw := f.readline(MAX_LINE+2):
            check(raw.endswith(b'\n') and len(raw)-1 <= MAX_LINE and b'\r' not in raw and raw != b'\n', 'JSONL_FORMAT')
            check(not raw.startswith(b'\xef\xbb\xbf'), 'JSON_BOM')
            obj = parse(raw.decode('utf-8'))
            check(isinstance(obj,dict), 'JSONL_OBJECT')
            yield obj

def validate(directory):
    root = Path(directory).absolute()
    check(root.is_dir() and not is_link(root), 'BUNDLE_PATH')
    check({p.name for p in root.iterdir()} == set(FILES+['manifest.json']), 'FILE_WHITELIST')
    check(all(p.is_file() and not is_link(p) for p in root.iterdir()), 'BUNDLE_SYMLINK')
    total = sum(p.stat().st_size for p in root.iterdir())
    check(total <= MAX_BUNDLE, 'BUNDLE_BUDGET')
    check((root/'manifest.json').stat().st_size <= MAX_LINE, 'MANIFEST_BUDGET')
    m = load(root/'manifest.json')
    fields(m,'schemaVersion provider source datasetVersion converterVersion normalizationVersion morphologyVersion rulesVersion identityHash datasetId counts files contentHash quality policyVersion')
    check([m['schemaVersion'],m['provider'],m['converterVersion'],m['normalizationVersion'],m['morphologyVersion'],m['rulesVersion'],m['policyVersion']]
          == [SCHEMA,PROVIDER,CONVERTER,NORMALIZATION,MORPHOLOGY,RULES,POLICY], 'VERSION_UNSUPPORTED')
    string(m['datasetVersion'],64)
    check(re.fullmatch('[\x21-\x7e]+',m['datasetVersion']), 'VERSION_ASCII')
    src = m['source']
    fields(src,'files sourceHash packageRevision packageMetadata versionStatus bankCount bankRows')
    number(src['bankCount'])
    check(src['bankCount']>0 and isinstance(src['files'],list) and src['versionStatus']=='PACKAGE_DECLARATION'
          and isinstance(src['packageMetadata'],dict) and src['packageMetadata'].get('format')==3
          and (src['packageRevision'] is None or isinstance(src['packageRevision'],str)), 'SOURCE_METADATA')
    names = []
    for f in src['files']:
        fields(f,'name sizeBytes sha256')
        check(re.fullmatch(r'(?:index|(?:term|tag|term_meta)_bank_[1-9][0-9]*)\.json',f['name']), 'SOURCE_PATH')
        number(f['sizeBytes']); digest(f['sha256']); names.append(f['name'])
    check(names == sorted(set(names),key=lambda s:s.encode('utf-8')), 'SOURCE_ORDER')
    check(src['sourceHash'] == hash_value(file_tuple(src['files'])), 'SOURCE_HASH')
    banks = sorted(int(n[10:-5]) for n in names if n.startswith('term_bank_'))
    check(banks == list(range(1,src['bankCount']+1)), 'SOURCE_BANK_SEQUENCE')
    check(isinstance(src['bankRows'],dict) and set(src['bankRows'])=={f'term_bank_{b}.json' for b in banks},'BANK_ROW_COUNTS')
    offsets={};offset=0
    for b in banks:
        name=f'term_bank_{b}.json';number(src['bankRows'][name]);offsets[name]=offset;offset+=src['bankRows'][name]
    ident = dataset_tuple(src['sourceHash'],m['datasetVersion'])
    check(m['identityHash']==hash_value(ident) and m['datasetId']==identity(ident), 'DATASET_IDENTITY')
    actual_files = [file_summary(root/name) for name in FILES]
    check(isinstance(m['files'],list),'PAYLOAD_FILES')
    for f in m['files']:
        fields(f,'name sizeBytes sha256');number(f['sizeBytes']);digest(f['sha256'])
    check(m['files']==actual_files and m['contentHash']==hash_value(file_tuple(actual_files)), 'CONTENT_HASH')
    fields(m['quality'],'technicalEligible')
    check(m['quality']['technicalEligible'] is True, 'NOT_TECHNICALLY_ELIGIBLE')
    entries = {}; keys = set(); source_owners=set(); previous=(-1,-1)
    for e in jsonl(root/'entries.jsonl'):
        fields(e,'entryId entryKey headword lemmaKey sourceOrdinal sectionOrder componentOrder lemmaMethod phonetics sourceLocator')
        loc = e['sourceLocator']; source_locator(loc)
        check(loc['bank'] in names and loc['ownerPath'].startswith('/definitions/'), 'ENTRY_LOCATOR')
        order=(number(e['sourceOrdinal']),number(e['sectionOrder']))
        check(loc['row']<src['bankRows'][loc['bank']] and order[0]==offsets[loc['bank']]+loc['row'],'SOURCE_ORDINAL')
        check(order > previous and e['componentOrder']==0, 'ENTRY_ORDER'); previous=order
        string(e['headword'],128)
        check(normalize(e['headword'])==e['lemmaKey'] and len(e['lemmaKey'])<=128, 'NORMALIZATION')
        check(e['lemmaMethod']=='SOURCE_HEADWORD', 'LEMMA_METHOD')
        check(e['entryId']==identity(entry_tuple(m['datasetId'],loc)), 'ENTRY_IDENTITY')
        check(e['entryKey']==f's{order[0]}:o{order[1]}' and len(e['entryKey'])<=80, 'ENTRY_KEY')
        locator_key=(loc['bank'],loc['row'],loc['ownerPath'])
        check(e['entryId'] not in entries and e['entryKey'] not in keys and locator_key not in source_owners, 'ENTRY_DUPLICATE')
        keys.add(e['entryKey']); source_owners.add(locator_key)
        check(isinstance(e['phonetics'],list), 'PHONETICS')
        for p in e['phonetics']:
            fields(p,'ipa accent'); string(p['ipa'],1024)
            check(p['accent'] in {'en-GB','en-US','unknown'}, 'ACCENT')
        entries[e['entryId']]={'pos':set(),'count':0,'paths':set(),'key':e['lemmaKey']}
    senses = set(); previous_entry=None; finished=set()
    for s in jsonl(root/'senses.jsonl'):
        fields(s,'senseId entryId senseKey providerOrder pos rawPos zh definitionEn examples labels translationSources sourceLocator')
        check(s['entryId'] in entries, 'SENSE_ORPHAN')
        e = entries[s['entryId']]
        if s['entryId'] != previous_entry:
            check(s['entryId'] not in finished, 'SENSE_ENTRY_ORDER')
            if previous_entry is not None: finished.add(previous_entry)
            previous_entry=s['entryId']
        fields(s['sourceLocator'],'sensePath'); path=string(s['sourceLocator']['sensePath'],2048)
        check(path.startswith('/definitions/'), 'SENSE_PATH')
        check(s['senseId']==identity(sense_tuple(s['entryId'],path)), 'SENSE_IDENTITY')
        check(s['senseId'] not in senses and path not in e['paths'], 'SENSE_DUPLICATE')
        check(number(s['providerOrder'])==e['count'] and s['senseKey']==f'p{e["count"]}', 'SENSE_ORDER')
        check(s['pos'] in POS, 'POS'); string(s['rawPos'],128,True)
        zh=string(s['zh'],65535)
        check(zh.strip() and ZH.search(zh) and len(zh.encode('utf-8'))<=65535, 'CHINESE')
        if s['definitionEn'] is not None: string(s['definitionEn'],65535)
        for name in ['examples','labels','translationSources']: array_strings(s[name])
        check(s['translationSources'], 'TRANSLATION_SOURCE')
        e['pos'].add(s['pos']); e['count']+=1; e['paths'].add(path); senses.add(s['senseId'])
    check(entries and all(e['count'] for e in entries.values()), 'ENTRY_WITHOUT_CHINESE')
    form_keys=set(); previous=None
    for f in jsonl(root/'forms.jsonl'):
        fields(f,'surfaceKey entryId relation priority evidence identityConfirmed')
        check(f['entryId'] in entries, 'FORM_ORPHAN')
        check(normalize(f['surfaceKey'])==f['surfaceKey'] and len(f['surfaceKey'])<=128, 'FORM_KEY')
        key=(f['surfaceKey'],f['entryId'],f['relation'])
        check(key not in form_keys and (previous is None or key > previous), 'FORM_ORDER')
        previous=key; form_keys.add(key)
        e=entries[f['entryId']]
        check(f['surfaceKey']!=e['key'], 'FORM_SELF')
        check(f['relation'] in {'INFLECTION','REDIRECT','NAVIGATION'} and type(f['identityConfirmed']) is bool, 'RELATION')
        check(isinstance(f['evidence'],list) and f['evidence'], 'EVIDENCE')
        check([canonical(ev) for ev in f['evidence']]==sorted(set(canonical(ev) for ev in f['evidence'])), 'EVIDENCE_ORDER')
        priorities=[]
        for ev in f['evidence']:
            check(ev['pos'] in POS, 'EVIDENCE_POS')
            kind=ev['kind']
            if kind=='LEMMINFLECT':
                fields(ev,'kind pos version lemma tags')
                check(ev['version']=='0.2.3' and ev['lemma']==e['key'], 'LIBRARY_EVIDENCE')
                check(f['relation']=='INFLECTION', 'LIBRARY_RELATION')
                from morphology import INFLECTION_TAGS
                check(isinstance(ev['tags'],list) and ev['tags'] and ev['tags']==sorted(set(ev['tags']))
                      and set(ev['tags'])<=INFLECTION_TAGS.get(ev['pos'],set()),'LIBRARY_INFLECTION_TAGS')
            else:
                fields(ev,'kind pos sourceLocator')
                check(kind in {'SOURCE_NAVIGATION','SOURCE_INFLECTION','SOURCE_FORM_NOTICE','SOURCE_NOUN_PLURAL'}, 'SOURCE_EVIDENCE')
                check(kind!='SOURCE_NOUN_PLURAL' or ev['pos']=='noun','NATIVE_PLURAL_POS')
                check(kind!='SOURCE_INFLECTION' or ev['pos']=='verb','NATIVE_VERB_POS')
                fields(ev['sourceLocator'],'bank row ownerPath sequence recordHash nodePath')
                loc=dict(ev['sourceLocator']); string(loc.pop('nodePath'),2048); source_locator(loc)
                check(loc['bank'] in names, 'EVIDENCE_BANK')
            if f['relation']=='INFLECTION':
                check(kind!='SOURCE_NAVIGATION' and ev['pos']!='unknown' and ev['pos'] in e['pos'], 'INFLECTION_IDENTITY')
                priorities.append(20 if kind=='LEMMINFLECT' else 10)
            else:
                check(f['relation']=='NAVIGATION', 'REDIRECT_REQUIRES_UNIMPLEMENTED_EXPLICIT_ALIAS_EVIDENCE')
                priorities.append(30)
        check(f['priority']==min(priorities), 'PRIORITY')
        check(f['identityConfirmed']==(f['relation']=='INFLECTION'), 'IDENTITY_CONFIRMED')
    q=load(root/'quality-report.json')
    fields(q,'schemaVersion counts inputHash diagnostics relations technicalEligible converterVersion rulesVersion morphologyResources')
    check(q['schemaVersion']==SCHEMA and q['technicalEligible'] is True and q['inputHash']==src['sourceHash'] and q['converterVersion']==CONVERTER and q['rulesVersion']==RULES, 'QUALITY')
    check(q['counts']==m['counts'], 'QUALITY_COUNTS')
    check(q['morphologyResources']==load(Path(__file__).parent/'resource-lock.json'), 'QUALITY_RESOURCE_LOCK')
    for name in ['diagnostics','relations']:
        check(isinstance(q[name],dict), 'QUALITY_DIAGNOSTICS')
        for key,value in q[name].items(): string(key,128);number(value)
    fields(m['counts'],'sourceRows rowsWithEntry entries senses forms')
    for v in m['counts'].values(): number(v)
    check(m['counts']['entries']==len(entries) and m['counts']['senses']==len(senses) and m['counts']['forms']==len(form_keys), 'COUNTS')
    check(m['counts']['sourceRows']==offset,'SOURCE_ROW_TOTAL')
    check(m['counts']['rowsWithEntry']<=len(entries)<=m['counts']['sourceRows']*100, 'SOURCE_COUNTS')
    return {'status':'PASS','schemaVersion':SCHEMA,'datasetId':m['datasetId'],'identityHash':m['identityHash'],
            'contentHash':m['contentHash'],'counts':m['counts'],'files':actual_files,'bundleBytes':total}
