"""Offline checks with frozen denominators. No production provider or NLP service."""
import collections
from pathlib import Path
from core import *
from validate import jsonl, validate
from morphology import forward_pairs, reverse_candidates, forward_evidence

def index_bundle(directory, with_senses=False):
    root=Path(directory)
    by_head=collections.defaultdict(list); entries={}
    for e in jsonl(root/'entries.jsonl'):
        e['pos']=set();e['senses']=[]
        entries[e['entryId']]=e;by_head[e['lemmaKey']].append(e)
    for s in jsonl(root/'senses.jsonl'):
        e=entries[s['entryId']];e['pos'].add(s['pos'])
        if with_senses:e['senses'].append(s)
    forms=collections.defaultdict(list)
    for f in jsonl(root/'forms.jsonl'):
        forms[f['surfaceKey']].append(f)
    return by_head,entries,forms

def candidates(query,heads,entries,forms,include_navigation=False):
    result=[];seen=set()
    for e in heads.get(query,[]):
        seen.add(e['entryId']);result.append((e,{'relation':'EXACT','identityConfirmed':True,'priority':0}))
    for form in sorted(forms.get(query,[]),key=lambda f:(f['priority'],entries[f['entryId']]['sourceOrdinal'],f['entryId'])):
        if not form['identityConfirmed'] and not include_navigation:continue
        if form['entryId'] in seen:continue
        seen.add(form['entryId']);result.append((entries[form['entryId']],form))
    return result

def verify_morphology(directory):
    validation=validate(directory)
    heads,entries,forms=index_bundle(directory)
    forward=forward_pairs(heads)
    forward_typed=forward_evidence(heads)
    reverse={(s,t) for s,t,p in reverse_candidates() if t in heads}
    generated={(s,entries[f['entryId']]['lemmaKey']) for s,values in forms.items() for f in values
               if f['identityConfirmed'] and any(e['kind']=='LEMMINFLECT' for e in f['evidence'])}
    compatible={(s,t) for s,t,p in reverse_candidates() if (s,t,p) in forward_typed and any(p in e['pos'] for e in heads.get(t,[]))}
    missing=compatible-generated;extra=generated-compatible
    check(not missing and not extra,'REVERSE_EXPORT_MISMATCH')
    return {'status':'PASS','datasetId':validation['datasetId'],'contentHash':validation['contentHash'],
            'headKeys':len(heads),'forwardPairs':len(forward),'reversePairsWithOaldTarget':len(reverse),
            'posCompatibleReversePairs':len(compatible),'generatedLibraryPairs':len(generated),
            'reverseExportMissing':len(missing),'reverseExportExtra':len(extra),
            'reverseNotForward':[list(p) for p in sorted(reverse-forward)],
            'forwardNotReverse':[list(p) for p in sorted(forward-reverse)],
            'historicalFour':[{'surface':s,'lemma':t,'oaldTarget':t in heads,'forward':(s,t) in forward,
                               'reverse':(s,t) in reverse,'exportedWithCompatiblePos':(s,t) in generated}
                              for s,t in [('okay','ok'),('real','rial'),('willing','will'),('daring','dare')]],
            'interpretation':'Full locked reverse surface domain, filtered to OALD entries, compatible actual POS and corroborating non-base forward inflection tags. Reverse-only/base-variant edges are excluded, not patched. Export equivalence is not semantic correctness.'}

def audit_source(directory,source,quality):
    """Replay source addresses for content/locator consistency; not semantic judgment."""
    from adapter import project
    manifest=load(Path(directory)/'manifest.json')
    for f in manifest['source']['files']:
        path=Path(source)/f['name']
        check(not is_link(path) and path.is_file() and path.stat().st_size==f['sizeBytes'] and file_hash(path)==f['sha256'],'AUDIT_SOURCE_CHANGED')
    todo=collections.defaultdict(list)
    for case in quality:
        for candidate in case['candidates']:
            entry=candidate['entry'];todo[entry['sourceLocator']['bank']].append((case['index'],candidate))
    results=[];checked=0
    for bank,candidates_in_bank in sorted(todo.items()):
        bank_rows=load(Path(source)/bank)
        for case_index,c in candidates_in_bank:
            entry=c['entry'];loc=entry['sourceLocator']
            owners,_,_=project(bank_rows[loc['row']],bank,loc['row'],entry['sourceOrdinal'])
            owner=next((o for o in owners if o['sourceLocator']['ownerPath']==loc['ownerPath']),None)
            check(owner is not None,'AUDIT_OWNER_MISSING')
            expected_senses=owner.pop('senses')
            expected_entry=dict(entryId=entry['entryId'],entryKey=entry['entryKey'],**owner)
            check(expected_entry==entry and entry['entryId']==identity(entry_tuple(manifest['datasetId'],loc)),'AUDIT_ENTRY_REPLAY')
            expected=[]
            for i,s in enumerate(expected_senses):
                expected.append(dict(senseId=identity(sense_tuple(entry['entryId'],s['sourceLocator']['sensePath'])),entryId=entry['entryId'],senseKey=f'p{i}',providerOrder=i,**s))
            check(expected==c['senses'],'AUDIT_SENSE_REPLAY')
            results.append({'sampleIndex':case_index,'entryId':entry['entryId'],'sourceLocator':loc,'senseCount':len(expected),'status':'PASS'})
            checked+=len(expected)
        del bank_rows
    return {'status':'PASS','candidateEntriesChecked':len(results),'sensesChecked':checked,'records':results,
            'method':'Reconstruct every candidate of the frozen 100-query source audit with the current adapter and compare to package; confirms source/content/locator consistency, not an independent semantic oracle.'}

def evaluate(directory,frequency_path,samples_path,private_output,source):
    output_outside_inputs(private_output,[directory,source,frequency_path,samples_path])
    validation=validate(directory)
    heads,entries,forms=index_bundle(directory,True)
    samples=load(samples_path)
    check(samples['referenceHash']==hash_value([samples['morphology'],samples['quality']]),'SAMPLE_FREEZE_HASH')
    frequency=load(frequency_path)
    queries=frequency['keys']
    totals=collections.Counter();bands=collections.defaultdict(collections.Counter);raw=[]
    for q in queries:
        original=q['key'];key=maybe_key(original)
        # Historical raw denominator is retained even when the formal normalizer rejects.
        trusted=candidates(key,heads,entries,forms) if key else []
        nav=candidates(key,heads,entries,forms,True) if key else []
        exact=bool(heads.get(key,[]));has_trusted=bool(trusted);has_nav=bool(nav)
        count=q.get('count',q.get('frequency',0))
        band=q.get('band','unknown')
        row={'query':original,'normalized':key,'occurrences':count,'band':band,
             'exactChinese':exact,'trustedChinese':has_trusted,'withNavigationChinese':has_nav,
             'navigationOnly':has_nav and not has_trusted,'unsupported':key is None}
        raw.append(row)
        for counter in [totals,bands[band]]:
            counter['types']+=1;counter['occurrences']+=count
            for label in ['exactChinese','trustedChinese','withNavigationChinese','navigationOnly','unsupported']:
                counter[label]+=int(row[label]);counter[label+'Weighted']+=count*int(row[label])
    morphology=[]
    for i,case in enumerate(samples['morphology']):
        query=normalize(case['surface']);found=candidates(query,heads,entries,forms)
        correct=[(e,f) for e,f in found if e['lemmaKey'] in case['acceptableLemmas'] and case['pos'] in e['pos']]
        morphology.append({'index':i,**case,'correctLemmaPosWithChinese':bool(correct),
                           'correctEntryIds':[e['entryId'] for e,_ in correct],
                           'otherLemmaKeys':sorted(set(e['lemmaKey'] for e,_ in found)-set(case['acceptableLemmas']))})
    quality=[]
    for i,case in enumerate(samples['quality']):
        found=candidates(normalize(case['query']),heads,entries,forms,True)
        quality.append({'index':i,**case,'candidates':[{'entry':{k:v for k,v in e.items() if k not in {'senses','pos'}},
                                                      'match':f,'senses':e['senses']} for e,f in found]})
    source_audit=audit_source(directory,source,quality)
    private=Path(private_output);private.mkdir(parents=True,exist_ok=False)
    save(private/'quality-candidates.json',quality)
    save(private/'morphology-results.json',morphology)
    save(private/'corpus-results.json',raw)
    # This report carries only pointers and independent references, never dictionary glosses.
    def summary(counter):
        c=dict(counter)
        for name in ['exactChinese','trustedChinese','withNavigationChinese','navigationOnly']:
            c[name+'Rate']=counter[name]/counter['types'] if counter['types'] else None
            c[name+'WeightedRate']=counter[name+'Weighted']/counter['occurrences'] if counter['occurrences'] else None
        return c
    return {'datasetId':validation['datasetId'],'contentHash':validation['contentHash'],
            'frequencyInputSha256':file_hash(frequency_path),'referenceHash':samples['referenceHash'],
            'sampleFileSha256':file_hash(samples_path),'fullCorpus':summary(totals),
            'sourceAudit':source_audit,
            'bands':{k:summary(v) for k,v in sorted(bands.items())},
            'morphology':{'n':len(morphology),'correctLemmaPosWithChinese':sum(r['correctLemmaPosWithChinese'] for r in morphology),
                          'failures':[r for r in morphology if not r['correctLemmaPosWithChinese']],
                          'semanticReview':'Exact accepted lemma and actual source POS plus nonempty independent Chinese; detailed source/content review is the separate 100-case AI audit, not human validation.'},
            'privateAuditFiles':{p.name:file_hash(p) for p in private.iterdir()},
            'limitations':['Historical raw denominators retained; corpus hit != correct contextual meaning',
                           'Navigation is reference-only, excluded from trusted coverage',
                           'The failed third EPUB is not repaired or silently included',
                           'References frozen before per-query evaluation; duplicate-reference correction happened after structural build counts, with original hashes preserved; not independent of historical R02 knowledge']}
