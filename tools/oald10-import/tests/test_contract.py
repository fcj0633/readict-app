import copy
import json
import sys
from pathlib import Path
import pytest

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from core import *
from adapter import project
from source import inventory
from bundle import build
from validate import validate, jsonl

def node(cls,content,**kwargs):
    return dict(tag='div',data={'class':cls},content=content,**kwargs)

def row(head,body,pos='noun'):
    return [head,'',pos,'',0,[dict(type='structured-content',content=body)],1,'']

def sense(zh='合成测试释义',en='synthetic test definition'):
    return node('oald-sense',[node('oald-chn',zh),node('oald-eng',en)])

def test_nested_definition_boundaries():
    body=node('oald-sense',[node('oald-chn','父义；同义表达'),node('oald-eng','parent'),
                           sense('子义','child'),node('oald-panel',node('oald-chn','面板')),
                           node('oald-ex-zh','例句')])
    owners,_,_=project(row('test',body),'term_bank_1.json',0,0)
    assert [s['zh'] for s in owners[0]['senses']]==['父义；同义表达','子义']
    assert owners[0]['senses'][0]['definitionEn']=='parent'

def test_phrase_header_and_grammar_are_not_definition():
    phrase=node('oald-sense',[node('oald-idiom-title','test out'),node('oald-chn','短语释义')])
    grammar=node('oald-sense',[node('oald-sense-header-numbered',[
        node('oald-tag-grammar',[dict(tag='span',lang='zh',content='及物动词')])])])
    owners,_,_=project(row('test',[phrase,grammar]),'term_bank_1.json',0,0)
    assert owners==[]
    panel=node('oald-panel',sense('面板内嵌义项'))
    owners,_,_=project(row('test',panel),'term_bank_1.json',0,0)
    assert owners==[]

def test_affixes_do_not_become_independent_words_after_normalization():
    for head,pos in [('-an','suffix'),('an','suffix'),('un-','prefix'),('bio-','combining-form')]:
        owners,edges,issues=project(row(head,sense(),pos),'term_bank_1.json',0,0)
        assert not owners and not edges and issues[0]['code']=='AFFIX_ENTRY_EXCLUDED'
    owners,_,_=project(row('an',sense(),'indef-article'),'term_bank_1.json',0,0)
    assert owners[0]['lemmaKey']=='an'

def test_explicit_top_level_plural_is_native_evidence_only():
    body=[node('oald-variant','(plural children /test/ /test/)'),sense()]
    _,edges,_=project(row('child',body),'term_bank_1.json',0,0)
    assert [(e['surfaceKey'],e['targetKey'],e['kind']) for e in edges]==[('children','child','SOURCE_NOUN_PLURAL')]
    nested=node('oald-sense',[node('oald-chn','测试'),node('oald-variant','(plural unrelated /test/)')])
    _,edges,_=project(row('child',nested),'term_bank_1.json',0,0)
    assert not edges
    body=[node('oald-variant','(plural alpha or beta /test/)'),sense()]
    _,edges,issues=project(row('child',body),'term_bank_1.json',0,0)
    assert not edges and issues[0]['code']=='COMPLEX_PLURAL_VARIANT_NOT_EXTRACTED'

def test_inline_definition_and_translation_source():
    header=node('oald-sense-header-numbered',[node('oald-def-num','1'),
        node('oald-head-main','synthetic definition')])
    body=node('oald-sense',[header,node('oald-chn',['甲；乙',node('oald-translation-source','测试来源')])])
    owners,_,_=project(row('test',body),'term_bank_1.json',0,0)
    s=owners[0]['senses'][0]
    assert (s['zh'],s['definitionEn'],s['translationSources'])==('甲；乙','synthetic definition',['测试来源'])

def test_form_notice_navigation_and_homograph():
    owners,edges,_=project(row('written',sense('write 的过去分词','past participle of write'),'verb'),'term_bank_1.json',0,0)
    assert owners==[] and edges[0]['targetKey']=='write'
    r=row('saw',sense());r[5].append(dict(type='structured-content',content=sense('第二独立来源')))
    owners,_,_=project(r,'term_bank_1.json',0,0)
    assert len(owners)==2 and owners[0]['sourceLocator']['ownerPath']!=owners[1]['sourceLocator']['ownerPath']

def test_strict_json_and_normalization():
    for bad in ['{"x":1,"x":2}','{"x":"\\ud800"}','[NaN]']:
        with pytest.raises(ValueError): parse(bad)
    assert normalize(' “ＣＡＮ’T!” ') == "can't"
    for bad in ['',None,'word word','abc\u200d','123','x'*129,'\ud800']:
        with pytest.raises(ValueError): normalize(bad)

def test_outputs_cannot_mutate_input_directories(tmp_path):
    src=tmp_path/'source';src.mkdir()
    with pytest.raises(ValueError,match='OUTPUT_INSIDE_INPUT'):build(src,src/'output','test')
    with pytest.raises(ValueError,match='OUTPUT_INSIDE_INPUT'):output_outside_inputs(src/'index.json',[src])
    assert list(src.iterdir())==[]

def test_failed_build_does_not_publish_or_change_source(tmp_path):
    src=tmp_path/'source';src.mkdir()
    save(src/'index.json',{'format':3})
    save(src/'term_bank_1.json',[row('test',node('oald-sense',node('oald-eng','English only')))])
    before={p.name:file_hash(p) for p in src.iterdir()}
    with pytest.raises(ValueError,match='ENTRY_WITHOUT_CHINESE'):build(src,tmp_path/'output','test')
    assert not (tmp_path/'output').exists() and not list(tmp_path.glob('output.partial-*'))
    assert {p.name:file_hash(p) for p in src.iterdir()}==before

def test_golden_python():
    fixture=load(Path(__file__).parents[1]/'fixtures/golden.json')
    for case in fixture['normalization']:
        value=None if case['codePoints'] is None else ''.join(chr(c) for c in case['codePoints'])
        try: result=normalize(value)
        except ValueError: result=None
        assert result==case['expected']
    for case in fixture['identity']:
        assert canonical(case['tuple'])==case['json']
        assert hash_value(case['tuple'])==case['sha256']
        assert identity(case['tuple'])==case['uuid']

@pytest.fixture
def package(tmp_path):
    src=tmp_path/'input';src.mkdir()
    save(src/'index.json',{'format':3,'revision':'synthetic'})
    save(src/'term_bank_1.json',[row('write',sense('写','to write'),'verb'),row('saw',sense('锯','tool')),
         row('see',sense('看','to see'),'verb'),['alias','','','','',[['write',['redirect']]],1,'']])
    out=tmp_path/'bundle'
    build(src,out,'test-1',inventory(src)['sourceHash'])
    return src,out

def reseal(root):
    m=load(root/'manifest.json');m['files']=[file_summary(root/n) for n in FILES]
    m['contentHash']=hash_value(file_tuple(m['files']));save(root/'manifest.json',m)

def test_build_identity_candidates_and_determinism(package,tmp_path):
    src,out=package
    other=tmp_path/'other';build(src,other,'test-1',inventory(src)['sourceHash'])
    assert all((out/n).read_bytes()==(other/n).read_bytes() for n in FILES+['manifest.json'])
    entries=list(jsonl(out/'entries.jsonl')); forms=list(jsonl(out/'forms.jsonl'))
    see=next(e['entryId'] for e in entries if e['lemmaKey']=='see')
    assert any(f['surfaceKey']=='saw' and f['entryId']==see and f['identityConfirmed'] for f in forms)
    assert any(f['surfaceKey']=='alias' and f['relation']=='NAVIGATION' and not f['identityConfirmed'] for f in forms)
    with pytest.raises(ValueError,match='OUTPUT_EXISTS'): build(src,out,'test-1')

@pytest.mark.parametrize('attack',['hash','senseOrphan','formOrphan','identity','duplicate','unicode','path','noChinese','boolean'])
def test_reject_bad_package(package,attack):
    _,out=package
    if attack=='path':
        (out/'unexpected').write_bytes(b'x')
    elif attack=='boolean':
        m=load(out/'manifest.json');m['quality']['technicalEligible']=1;save(out/'manifest.json',m)
    elif attack in {'formOrphan','identity'}:
        forms=list(jsonl(out/'forms.jsonl'))
        if attack=='formOrphan': forms[0]['entryId']='00000000-0000-0000-0000-000000000000'
        else:
            f=next(f for f in forms if f['relation']=='NAVIGATION');f['identityConfirmed']=True
        (out/'forms.jsonl').write_bytes(b''.join((canonical(f)+'\n').encode() for f in forms));reseal(out)
    else:
        senses=list(jsonl(out/'senses.jsonl'))
        if attack=='senseOrphan': senses[0]['entryId']='00000000-0000-0000-0000-000000000000'
        if attack=='noChinese': senses[0]['zh']='only English'
        raw=b''.join((canonical(s)+'\n').encode() for s in senses)
        if attack=='hash': raw+=b' '
        if attack=='duplicate': raw=raw.replace(b'"pos":',b'"pos":"noun","pos":',1)
        if attack=='unicode': raw=raw.replace(b'"zh":',b'"invalid":"\\ud800","zh":',1)
        (out/'senses.jsonl').write_bytes(raw)
        if attack!='hash': reseal(out)
    with pytest.raises((ValueError,UnicodeError)): validate(out)

def test_input_gap_duplicate_and_symlink(tmp_path):
    save(tmp_path/'index.json',{'format':3})
    save(tmp_path/'term_bank_2.json',[])
    with pytest.raises(ValueError,match='BANK_SEQUENCE'): inventory(tmp_path)
    (tmp_path/'term_bank_2.json').rename(tmp_path/'term_bank_01.json')
    with pytest.raises(ValueError,match='BANK_NAME'): inventory(tmp_path)

def test_jsonl_budget_and_framing(tmp_path,monkeypatch):
    import validate as module
    p=tmp_path/'x.jsonl';monkeypatch.setattr(module,'MAX_LINE',8)
    for raw in [b'{}',b'\n',b'{"x":1234567}\n',b'{}\r\n',b'\xef\xbb\xbf{}\n']:
        p.write_bytes(raw)
        with pytest.raises((ValueError,UnicodeError)):list(jsonl(p))

def test_windows_junction_cannot_be_an_input_root(tmp_path):
    import os,subprocess
    if os.name!='nt':pytest.skip('Windows junction guard')
    target=tmp_path/'target';target.mkdir();link=tmp_path/'junction'
    result=subprocess.run(['cmd','/c','mklink','/J',str(link),str(target)],capture_output=True)
    assert result.returncode==0
    try:
        assert is_link(link)
        with pytest.raises(ValueError,match='INPUT_DIRECTORY'):inventory(link)
        with pytest.raises(ValueError,match='BUNDLE_PATH'):validate(link)
        with pytest.raises(ValueError,match='INPUT_SYMLINK'):inventory(tmp_path)
    finally:
        os.rmdir(link)

def test_morphology_resource_lock():
    from morphology import verify_resources
    assert verify_resources()['lemminflect']=='0.2.3'
    from morphology import forward_evidence
    evidence=forward_evidence({'see','rial'})
    assert ('saw','see','verb') in evidence
    assert ('real','rial','noun') not in evidence

def test_committed_synthetic_contract_and_schema(tmp_path):
    root=Path(__file__).parents[1]
    build(root/'fixtures/synthetic-source',tmp_path/'rebuild','synthetic-1')
    schema=load(root/'schema.json')['$defs']
    for filename,kind in [('manifest.json','manifest'),('entries.jsonl','entry'),('senses.jsonl','sense'),('forms.jsonl','form'),('quality-report.json','quality')]:
        assert (tmp_path/'rebuild'/filename).read_bytes()==(root/'fixtures/synthetic-bundle'/filename).read_bytes()
        values=list(jsonl(tmp_path/'rebuild'/filename))
        assert all(set(v)==set(schema[kind]['required']) for v in values)
