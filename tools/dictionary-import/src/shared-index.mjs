// E03 only. Reachability never proves lexical identity.
import { createHash } from 'node:crypto';
import { literalKey } from './references.mjs';
import { normalize } from './normalize.mjs';
export const optionalEdge = r => !r.root && (r.required === undefined ? ['SEE_ALSO','COMPARE'].includes(r.kind) : r.required === false);
export const stableId = tuple => createHash('sha256').update(JSON.stringify(tuple)).digest('hex');
export function relationEdges(source,result) {
  const edges=[];
  result.references.forEach((ref,ri)=>ref.targets.forEach((t,ti)=>{
    const edgeId=stableId(['edge-e03-v1',source.sourceOrdinal,ref.region??null,ref.componentOrder??0,ref.sourceRange??null,ri,ti,t.target]);
    t.edgeId=edgeId;
    edges.push({edgeId,sourceOrdinal:source.sourceOrdinal,region:ref.region??null,componentOrder:ref.componentOrder??0,
      sourceRange:t.sourceRange??ref.sourceRange??null,sourceRecordHash:source.sourceRecordHash,targetLiteral:t.target,
      required:!optionalEdge(ref),kind:ref.kind,conflict:ref.conflict,refIndex:ri,targetIndex:ti});
  }));
  result.notes.filter(n=>n.kind==='EXPLICIT_INFLECTION').forEach((n,ni)=>edges.push({edgeId:stableId(['inflection-edge-e03',source.sourceOrdinal,n.region,n.componentOrder,n.sourceRange,ni,n.target]),sourceOrdinal:source.sourceOrdinal,sourceRecordHash:source.sourceRecordHash,region:n.region,componentOrder:n.componentOrder??0,sourceRange:n.sourceRange,targetLiteral:n.target,required:true,kind:'INFLECTION',noteIndex:ni}));
  return edges;
}
const add=(map,key,value)=>{if(!map.has(key))map.set(key,[]);map.get(key).push(value);};
export class SharedIndex {
  constructor(){this.sources=new Map();this.raw=new Map();this.heads=new Map();this.components=new Map();this.query=new Map();}
  add(source,result){
    const cs=[...result.regions,...result.quarantinedRegions].map(e=>({componentKey:e.entryKey,sourceOrdinal:source.sourceOrdinal,region:e.sectionOrder,componentOrder:e.componentOrder,headword:e.headword,pos:[...new Set(e.senses.map(s=>s.pos))],sourceRange:e.sourceRange}));
    const row={sourceOrdinal:source.sourceOrdinal,indexKey:source.indexKey,available:result.outcome==='ENTRY',outcome:result.outcome,components:cs.map(c=>c.componentKey),edges:relationEdges(source,result),roots:result.references.filter(r=>r.root)};
    this.sources.set(source.sourceOrdinal,row);add(this.raw,literalKey(source.indexKey),row.sourceOrdinal);
    for(const c of cs){this.components.set(c.componentKey,c);add(this.heads,literalKey(c.headword),c.componentKey);try{add(this.query,normalize(c.headword),c.componentKey);}catch{/* query support is independent */}}
  }
  resolveComponent(componentKey){
    const c=this.components.get(componentKey);if(!c)return [{status:'COMPONENT_UNRESOLVED',path:[componentKey]}];
    return [{status:this.sources.get(c.sourceOrdinal)?.available?'TARGET_PRESENT':'TARGET_QUARANTINED',sourceOrdinal:c.sourceOrdinal,targetComponentKey:c.componentKey,headword:c.headword,pos:c.pos,path:[c.componentKey]}];
  }
  resolve(target,{pos=null,maxHops=8}={}){
    const results=[];let visits=0;
    const walk=(word,path,hops)=>{
      if(++visits>1024){if(!results.some(r=>r.status==='BRANCH_BUDGET'))results.push({status:'BRANCH_BUDGET',path});return;}
      if(/\s/u.test(word)){results.push({status:'OUT_OF_SCOPE_PHRASE',path});return;}
      const literal=literalKey(word),ordinals=this.raw.get(literal);
      const branches=ordinals?.map(o=>({row:this.sources.get(o)}))??(this.heads.get(literal)??[]).map(k=>({component:this.components.get(k),row:this.sources.get(this.components.get(k).sourceOrdinal)}));
      if(!branches.length){results.push({status:'DANGLING',path:[...path,'literal:'+literal]});return;}
      for(const {row,component} of branches){
        const node=component?.componentKey??'source:'+row.sourceOrdinal;
        if(path.includes(node)){results.push({status:'CYCLE',sourceOrdinal:row.sourceOrdinal,path:[...path,node]});continue;}
        const nextPath=[...path,node];
        if(row.outcome==='ALIAS'){
          if(hops>=maxHops){results.push({status:'HOP_LIMIT',sourceOrdinal:row.sourceOrdinal,path:nextPath});continue;}
          for(const ref of row.roots)if(ref.conflict)results.push({status:'DISPLAY_CONFLICT',sourceOrdinal:row.sourceOrdinal,path:nextPath});else for(const t of ref.targets)walk(t.target,nextPath,hops+1);
          continue;
        }
        let cs=component?[component]:row.components.map(k=>this.components.get(k));
        const exact=cs.filter(c=>literalKey(c.headword)===literal);
        cs=exact.length?exact:cs.filter(c=>c.componentOrder===0);
        if(pos)cs=cs.filter(c=>c.pos.includes(pos));
        if(!cs.length){results.push({status:row.available?'COMPONENT_UNRESOLVED':'TARGET_QUARANTINED',sourceOrdinal:row.sourceOrdinal,path:nextPath});continue;}
        for(const c of cs)results.push({status:row.available?'TARGET_PRESENT':'TARGET_QUARANTINED',sourceOrdinal:row.sourceOrdinal,targetComponentKey:c.componentKey,headword:c.headword,pos:c.pos,path:[...nextPath,c.componentKey]});
      }
    };
    walk(target,[],0);
    const seen=new Set();return results.filter(r=>{const k=JSON.stringify(r);if(seen.has(k))return false;seen.add(k);return true;});
  }
  *snapshot(){for(const row of this.sources.values())yield {...row,componentData:row.components.map(k=>this.components.get(k))};}
  static restore(rows){const index=new SharedIndex();for(const original of rows){const {componentData,...row}=original;index.sources.set(row.sourceOrdinal,row);add(index.raw,literalKey(row.indexKey),row.sourceOrdinal);for(const c of componentData){index.components.set(c.componentKey,c);add(index.heads,literalKey(c.headword),c.componentKey);try{add(index.query,normalize(c.headword),c.componentKey);}catch{}}}return index;}
  stabilize(watch=()=>{}){
    let changed,iterations=0;
    do{changed=false;iterations++;for(const row of this.sources.values())if(row.available&&row.edges.some(e=>e.required&&(e.conflict||this.resolve(e.targetLiteral).some(r=>r.status!=='TARGET_PRESENT')))){row.available=false;changed=true;}watch();}while(changed);
    return iterations;
  }
}
export function edgeDecisions(source,result,index,rulesVersion){
  const edges=relationEdges(source,result),issues=[];let blocked=false;
  for(const edge of edges){
    edge.results=index.resolve(edge.targetLiteral);edge.blocked=edge.required&&(edge.conflict||edge.results.some(r=>r.status!=='TARGET_PRESENT'));
    blocked ||= edge.blocked;
    const failures=edge.results.filter(r=>r.status!=='TARGET_PRESENT');
    if(edge.conflict)failures.push({status:'DISPLAY_CONFLICT',path:[]});
    for(const branch of failures){const code=(edge.kind==='INFLECTION'?'INFLECTION_':'REFERENCE_')+branch.status;
      issues.push({sourceOrdinal:source.sourceOrdinal,indexKey:source.indexKey,edgeId:edge.edgeId,issueId:stableId([edge.edgeId,code,branch]),region:edge.region,componentOrder:edge.componentOrder,field:'relation',issueCode:code,severity:edge.required?'ERROR':'WARNING',required:edge.required,rulesVersion,sourceRecordHash:source.sourceRecordHash,sourceRange:edge.sourceRange,branch,disposition:'PENDING_REVIEW'});
    }
    if(edge.refIndex!==undefined){const ref=result.references[edge.refIndex];ref.resolutions??=[];ref.resolutions.push({edgeId:edge.edgeId,target:edge.targetLiteral,results:edge.results});}
  }
  return {edges,issues,blocked};
}
