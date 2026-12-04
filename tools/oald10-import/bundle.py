"""Streaming payload writer with atomic publication; no database operations."""
import collections
import os
import shutil
import tempfile
import time
from pathlib import Path
from adapter import project
from core import *
from source import inventory, rows
from morphology import verify_resources, reverse_candidates, forward_evidence

def write_row(stream, value):
    raw = (canonical(value)+'\n').encode('utf-8')
    check(len(raw)-1 <= MAX_LINE, 'LINE_BUDGET')
    stream.write(raw)

def build(source, destination, version, expected_source_hash=None):
    from validate import validate
    start = time.perf_counter()
    check(isinstance(version, str) and 0 < len(version) <= 64, 'DATASET_VERSION')
    destination = Path(destination).absolute()
    output_outside_inputs(destination,[source])
    check(not destination.exists(), 'OUTPUT_EXISTS')
    destination.parent.mkdir(parents=True, exist_ok=True)
    src = inventory(source)
    if expected_source_hash:
        check(src['sourceHash'] == expected_source_hash, 'INPUT_FINGERPRINT')
    resource_lock = verify_resources()
    ident = dataset_tuple(src['sourceHash'], version)
    dataset_id = identity(ident)
    temp = Path(tempfile.mkdtemp(prefix=destination.name+'.partial-', dir=destination.parent))
    head_entries = collections.defaultdict(list)
    entries = {}
    pending = []
    counts = collections.Counter({k:0 for k in ['sourceRows','rowsWithEntry','entries','senses','forms']})
    diagnostic_counts = collections.Counter()
    diagnostic_path = destination.parent/(destination.name+'-diagnostics.jsonl')
    check(not diagnostic_path.exists(), 'DIAGNOSTIC_OUTPUT_EXISTS')
    try:
        with (temp/'entries.jsonl').open('wb') as ef, (temp/'senses.jsonl').open('wb') as sf, diagnostic_path.open('xb') as df:
            for ordinal, bank, row_no, row in rows(source, src):
                counts['sourceRows'] += 1
                owners, edges, issues = project(row, bank, row_no, ordinal)
                counts['rowsWithEntry'] += bool(owners)
                for issue in issues:
                    diagnostic_counts[issue['code']] += 1
                    write_row(df, issue)
                for owner in owners:
                    senses = owner.pop('senses')
                    entry_id = identity(entry_tuple(dataset_id,owner['sourceLocator']))
                    entry_key = f's{ordinal}:o{owner["sectionOrder"]}'
                    entry = dict(entryId=entry_id,entryKey=entry_key,**owner)
                    write_row(ef, entry)
                    counts['entries'] += 1
                    head_entries[entry['lemmaKey']].append(entry_id)
                    entries[entry_id] = {'pos':set(s['pos'] for s in senses),'key':entry['lemmaKey']}
                    for order, sense in enumerate(senses):
                        sid = identity(sense_tuple(entry_id,sense['sourceLocator']['sensePath']))
                        write_row(sf, dict(senseId=sid,entryId=entry_id,senseKey=f'p{order}',providerOrder=order,**sense))
                        counts['senses'] += 1
                pending.extend(edges)
        # A source changed while it was read must never produce a published package.
        check(inventory(source)['sourceHash'] == src['sourceHash'], 'INPUT_CHANGED_DURING_BUILD')
        forms = {}
        edge_stats = collections.Counter()
        def add(surface, target, pos, kind, evidence):
            if surface == target:
                edge_stats['self'] += 1
                return
            targets = head_entries.get(target, [])
            if not targets:
                edge_stats['unresolved'] += 1
            for entry_id in targets:
                compatible = pos != 'unknown' and pos in entries[entry_id]['pos']
                if kind == 'SOURCE_NAVIGATION':
                    relation, priority, confirmed = 'NAVIGATION', 30, False
                elif compatible:
                    relation, priority, confirmed = 'INFLECTION', (20 if kind == 'LEMMINFLECT' else 10), True
                else:
                    edge_stats['posUnknownOrMismatch'] += 1
                    # Keep uncertain source relations as reference only; incompatible
                    # library candidates are excluded rather than offered as identities.
                    if kind == 'LEMMINFLECT':
                        continue
                    relation, priority, confirmed = 'NAVIGATION', 30, False
                ev = dict(kind=kind,pos=pos,**evidence)
                k = (surface,entry_id,relation)
                if k not in forms:
                    forms[k] = {'surfaceKey':surface,'entryId':entry_id,'relation':relation,
                                'priority':priority,'evidence':[],'identityConfirmed':confirmed}
                forms[k]['priority'] = min(forms[k]['priority'],priority)
                forms[k]['evidence'].append(ev)
                edge_stats[kind] += 1
        nav_graph=collections.defaultdict(set)
        for edge in pending:
            if edge['kind']=='SOURCE_NAVIGATION':
                nav_graph[edge['surfaceKey']].add(edge['targetKey'])
        # Detect back edges for diagnosis only; no recursive alias resolution.
        colors={};cycle_edges=set()
        for origin in sorted(nav_graph):
            if colors.get(origin): continue
            colors[origin]=1;stack=[(origin,iter(sorted(nav_graph[origin])))]
            while stack:
                current,children=stack[-1]
                target=next(children,None)
                if target is None:
                    colors[current]=2;stack.pop()
                elif colors.get(target)==1:
                    cycle_edges.add((current,target))
                elif not colors.get(target) and target in nav_graph:
                    colors[target]=1;stack.append((target,iter(sorted(nav_graph[target]))))
        edge_stats['navigationBackEdges']=len(cycle_edges)
        with diagnostic_path.open('ab') as df:
            for edge in pending:
                code = ('RELATION_SELF' if edge['surfaceKey']==edge['targetKey'] else
                        'RELATION_CYCLE' if (edge['surfaceKey'],edge['targetKey']) in cycle_edges else
                        'RELATION_UNRESOLVED' if edge['targetKey'] not in head_entries else None)
                if code:
                    write_row(df,dict(code=code,surfaceKey=edge['surfaceKey'],targetKey=edge['targetKey'],
                                      sourceLocator=dict(edge['locator'],nodePath=edge['path'])))
                add(edge['surfaceKey'], edge['targetKey'], edge['pos'], edge['kind'],
                    {'sourceLocator':dict(edge['locator'],nodePath=edge['path'])})
        del pending
        forward=forward_evidence(head_entries)
        for surface, target, pos in reverse_candidates():
            if target in head_entries:
                tags=forward.get((surface,target,pos))
                if not tags:
                    edge_stats['libraryReverseWithoutForwardInflection']+=1
                    continue
                add(surface,target,pos,'LEMMINFLECT',{'version':'0.2.3','lemma':target,'tags':sorted(tags)})
        with (temp/'forms.jsonl').open('wb') as ff:
            for k in sorted(forms):
                form = forms[k]
                form['evidence'] = [parse(v) for v in sorted({canonical(e) for e in form['evidence']})]
                write_row(ff,form)
                counts['forms'] += 1
        quality = {'schemaVersion':SCHEMA,'counts':dict(counts),'inputHash':src['sourceHash'],
                   'diagnostics':dict(sorted(diagnostic_counts.items())),
                   'relations':dict(sorted(edge_stats.items())), 'technicalEligible':True,
                   'converterVersion':CONVERTER,'rulesVersion':RULES,'morphologyResources':resource_lock}
        save(temp/'quality-report.json',quality)
        summaries = [file_summary(temp/name) for name in FILES]
        manifest = {'schemaVersion':SCHEMA,'provider':PROVIDER,'source':src,'datasetVersion':version,
                    'converterVersion':CONVERTER,'normalizationVersion':NORMALIZATION,
                    'morphologyVersion':MORPHOLOGY,'rulesVersion':RULES,'identityHash':hash_value(ident),
                    'datasetId':dataset_id,'counts':dict(counts),'files':summaries,
                    'contentHash':hash_value(file_tuple(summaries)),
                    'quality':{'technicalEligible':True},'policyVersion':POLICY}
        save(temp/'manifest.json',manifest)
        result = validate(temp)
        os.rename(temp,destination)
        result.update(buildSeconds=time.perf_counter()-start,diagnosticsFile=diagnostic_path.name)
        if os.name=='nt':
            import ctypes
            from ctypes import wintypes
            class Memory(ctypes.Structure):
                _fields_=[('cb',wintypes.DWORD),('PageFaultCount',wintypes.DWORD)]+[(n,ctypes.c_size_t) for n in
                    ['PeakWorkingSetSize','WorkingSetSize','QuotaPeakPagedPoolUsage','QuotaPagedPoolUsage',
                     'QuotaPeakNonPagedPoolUsage','QuotaNonPagedPoolUsage','PagefileUsage','PeakPagefileUsage']]
            memory=Memory();memory.cb=ctypes.sizeof(memory)
            kernel=ctypes.WinDLL('kernel32',use_last_error=True);psapi=ctypes.WinDLL('psapi',use_last_error=True)
            kernel.GetCurrentProcess.restype=wintypes.HANDLE
            psapi.GetProcessMemoryInfo.argtypes=[wintypes.HANDLE,ctypes.POINTER(Memory),wintypes.DWORD]
            check(psapi.GetProcessMemoryInfo(kernel.GetCurrentProcess(),ctypes.byref(memory),memory.cb)!=0,'MEMORY_MEASUREMENT_FAILED')
            result['peakWorkingSetBytes']=memory.PeakWorkingSetSize
        return result
    except BaseException:
        if temp.exists():
            check(not is_link(temp) and temp.resolve().parent==destination.parent.resolve()
                  and temp.name.startswith(destination.name+'.partial-'),'CLEANUP_PATH')
            shutil.rmtree(temp)
        # Keep diagnostics on failure for investigation; never publish incomplete data.
        raise
