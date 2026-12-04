import {lexicalUnits,segmentE02} from './segment.mjs';
import {senseRole,supportsSense,labelFeatures} from './scope-identity.mjs';
import {explicitForms} from './forms.mjs';
import {literalKey} from './references.mjs';
import {range,nodes} from './evidence.mjs';

export const grammaticalFeatures=Object.freeze(['SOURCE_LISTED_FORM','PLURAL','PAST_TENSE','PAST_PARTICIPLE','PRESENT_PARTICIPLE','COMPARATIVE','SUPERLATIVE','SPELLING_VARIANT','CONTRACTION','THIRD_PERSON']);
export function localizedRelation(body){
  const m=body.match(/(?:动词)?[（(]([A-Za-z][A-Za-z'’-]*)[）)]\s*[（(]?的([^。.!?]*?(?:过去式|过去分词|现在分词|复数形式|比较级|最高级|现在时|现在式)[^。.!?]*)[。.]?$/u);
  if(!m)return null;
  let features=labelFeatures(m[2]);
  if(/过去式/u.test(m[2]))features=[...new Set([...features.filter(f=>f!=='PLURAL'),'PAST_TENSE'])];
  if(/现在时|现在式/u.test(m[2]))features=['SOURCE_LISTED_FORM'];
  if(/第三人称单数现在(?:时|式)/u.test(m[2]))features=['THIRD_PERSON'];
  // A named present form with first/second-person agreement has no third-person
  // claim. The original agreement is preserved; the target table must confirm it.
  if(!features.length&&/现在时/u.test(m[2]))features=['SOURCE_LISTED_FORM'];
  if(!features.length)return null;
  const english=body.slice(0,m.index);
  if(!/^(?:[A-Za-z][A-Za-z'’-]*\s+(?:is|are)\s+)?(?:(?:the|a)\s+)?(?:plural|past tense|past participle|present participle|comparative|superlative|first|second|third)\b/iu.test(english.trim()))return null;
  const explicit=english.match(/\bof\s+([A-Za-z][A-Za-z'’-]*)[.;]/iu);
  if(explicit&&literalKey(explicit[1])!==literalKey(m[1]))return null;
  let englishFeatures=[];
  if(explicit){const assertion=english.slice(0,explicit.index);englishFeatures=labelFeatures(assertion);if(/past tense/iu.test(assertion))englishFeatures=[...new Set([...englishFeatures.filter(f=>f!=='PLURAL'),'PAST_TENSE',...(/past participle/iu.test(assertion)?['PAST_PARTICIPLE']:[])])];if(/present tense/iu.test(assertion))englishFeatures=/third person singular/iu.test(assertion)?['THIRD_PERSON']:['SOURCE_LISTED_FORM'];if(englishFeatures.length&&JSON.stringify([...englishFeatures].sort())!==JSON.stringify([...features].sort()))return null;}
  const copula=body.slice(0,m.index).match(/是\s*$/u),boundary=copula?m.index-copula[0].length:m.index;
  return {target:m[1],features,relation:m[2],boundary,zh:body.slice(boundary),requiresCrossEvidence:!explicit||!englishFeatures.length,ruleId:'R1_LOCALIZED_INFLECTION_ASSERTION'};
}
export function segmentR1(body,{rawPos,headword,...opts}={}){
  const old=segmentE02(body,{headword,...opts});if(old)return old;
  const rel=localizedRelation(body);if(rel)return {zh:rel.zh,boundary:rel.boundary,ruleId:'R1_LOCALIZED_RELATION_BOUNDARY'};
  const number=body.match(/^([A-Za-z][A-Za-z'’-]*) is the number ([0-9]+)\.\s+\2$/u);
  if(number&&/^(?:NUM|CARD)$/u.test(rawPos??'')&&literalKey(number[1])===literalKey(headword??''))return {zh:number[2],boundary:body.lastIndexOf(number[2]),ruleId:'R1_TYPED_NUMERIC_DEFINITION'};
  const candidates=[];
  for(const m of body.matchAll(/\s+/gu)){
    const boundary=m.index+m[0].length,prefix=body.slice(0,m.index),suffix=body.slice(boundary);
    if(!/[.!?]["”']?$/u.test(prefix)||/\p{Script=Han}/u.test(prefix)||!/[A-Za-z]/u.test(prefix)||!lexicalUnits(prefix)||/[→←]/u.test(prefix))continue;
    const start=suffix.replace(/^(?:[（(][A-Za-z][A-Za-z ,.'’\-]*[）)])+/u,'');
    if(/^(?:\p{Script=Han}|[（(][^）)]*\p{Script=Han})/u.test(start))candidates.push(boundary);
  }
  return candidates.length===1?{zh:body.slice(candidates[0]),boundary:candidates[0],ruleId:'R1_COMPLETE_SENTENCE_LOCALIZED_SUFFIX'}:null;
}
export function senseRoleR1(args,split){
  const original=senseRole(args);if(original.relation?.sourceConflict)return {contentRole:'UNRESOLVED',ruleId:'R1_SOURCE_RELATION_FEATURE_CONFLICT',relation:original.relation,displayEligible:false};
  const contracted=contractionEvidence(args.body);if(contracted)return {contentRole:'RELATION_ONLY',ruleId:'R1_COMPLETE_CONTRACTION_ASSERTION',relation:contracted,displayEligible:true};
  if(split.ruleId==='R1_TYPED_NUMERIC_DEFINITION')return {contentRole:'INDEPENDENT',ruleId:'R1_EXPLICIT_NUMERIC_IDENTITY'};
  const rel=localizedRelation(args.body);if(rel)return {contentRole:'RELATION_ONLY',ruleId:'R1_LOCALIZED_INFLECTION_ASSERTION',relation:{category:'INFLECTION',target:rel.target,features:rel.features},displayEligible:true};
  if(/^(?:[A-Za-z][A-Za-z'’-]*\s+(?:is|are)\s+)?(?:the\s+)?(?:first|second|third|plural)\b[^.!?]*\bpresent tense of\b/iu.test(args.body))return {contentRole:'UNRESOLVED',ruleId:'R1_PRESENT_FORM_ASSERTION_UNPROVEN',displayEligible:false};
  if(/^(?:参见|见|同)[A-Za-z]/u.test(args.zh))return {contentRole:'RELATION_ONLY',ruleId:'R1_NAVIGATION_ONLY',relation:{category:'NAVIGATION'},displayEligible:true};
  const old=original;if(old.contentRole==='INDEPENDENT'||old.contentRole==='RELATION_ONLY')return old;
  const prefix=args.body.slice(0,args.body.indexOf(args.zh)).trim();
  if(args.boundary&&/\p{Script=Han}/u.test(args.zh)&&/^(?:\([\p{Script=Latin} ,'-]+\)|[\p{Script=Latin}][\p{Script=Latin}\p{M}'’/\-]*[²³]?)(?:\s*\([\p{Script=Latin} 0-9,'-]+\))*$/u.test(prefix))return {contentRole:'INDEPENDENT',ruleId:'R1_TYPED_LEXICAL_EXPANSION'};
  if(args.boundary&&/\p{Script=Han}/u.test(args.zh)&&/^(?:a|an|the)\b/iu.test(prefix)&&/\b(?:for example|such as)\b.*\b(?:past tense|past participle|plural|comparative|superlative) of\b/iu.test(prefix))return {contentRole:'INDEPENDENT',ruleId:'R1_DEFINITION_WITH_GRAMMAR_EXAMPLE'};
  return old;
}
export function contractionEvidence(body){
  const start=body.match(/^(?:[A-Za-z][A-Za-z'’-]*\s+(?:is|are)\s+)?(?:(?:the|a|an)\s+)?(?:(?:usual spoken|spoken|contracted|shortened|negative|poetic)\s+)?(?:form|contraction) of\s+(["“][^"”]+["”](?:\s+or\s+["“][^"”]+["”])*)/iu);
  if(!start)return null;
  const expansions=[...start[1].matchAll(/["“]([^"”]+)["”]/gu)].map(m=>m[1].replace(/[.,]$/u,'').trim()).filter(s=>/^[A-Za-z]+(?:\s+[A-Za-z]+)*$/u.test(s));
  return expansions.length?{category:'CONTRACTION',identityProven:false,expansions:[...new Set(expansions)],negative:expansions.some(s=>/\bnot\b|^cannot$/iu.test(s)),qualifiers:/auxiliary verb/iu.test(body)?['AUXILIARY_USE']:[]}:null;
}
export function gradeEvidence(major,headword,paragraph=null){
  const escaped=headword.replace(/[.*+?^${}()|[\]\\]/gu,'\\$&'),pattern=new RegExp('\\b(?:very|rather|quite|extremely|so|too|more|most|less|least|slightly|fairly)\\s+'+escaped+'(?=$|[^A-Za-z])','iu'),out=[];
  const definitions=nodes(major,n=>n.tagName==='p').filter(p=>range(p)).sort((a,b)=>range(a).startOffset-range(b).startOffset);
  function walk(n,inExample=false){if(['script','style','template'].includes(n.tagName))return;const inside=inExample||(n.attrs??[]).some(a=>a.name==='class'&&a.value.split(/\s/u).includes('exampleLists'));if(inside&&n.nodeName==='#text'&&pattern.test(n.value)&&range(n)){const owner=definitions.filter(p=>range(p).endOffset<=range(n).startOffset).at(-1);if(!paragraph||owner===paragraph)out.push({sourceRange:range(n),ruleId:'R1_SOURCE_DEGREE_EXAMPLE'});}for(const c of n.childNodes??[])walk(c,inside);}
  walk(major);return out;
}
export function auxiliaryScope(s,feature,surface,ownerForms){
  const body=s.lexicalText??'',named=body.match(/^(?:You use (?:the )?forms? |The forms? )([A-Za-z]+(?:(?:\s*,\s*|\s+(?:and|or)\s+)[A-Za-z]+)*)\s+with\b/iu)??body.match(/^You use ([A-Za-z]+\s+(?:and|or)\s+[A-Za-z]+)\s+with\b/iu);
  if(named){const forms=named[1].split(/\s*,\s*|\s+(?:and|or)\s+/iu).map(literalKey);if(forms.some(f=>!ownerForms.map(literalKey).includes(f))||!forms.includes(literalKey(surface)))return false;}
  else if(/^(?:You use (?:the )?forms? |The forms? )/iu.test(body))return false;
  if(['PAST_PARTICIPLE','PRESENT_PARTICIPLE'].includes(feature)){
    if(/\bwith a past participle to form the passive voice\b/iu.test(body))return true;
    if(feature==='PAST_PARTICIPLE'&&/\bwith a present participle to form the continuous tenses\b/iu.test(body))return true;
    return feature==='PRESENT_PARTICIPLE'&&!!named&&/^The form\b/iu.test(body)&&/\bintroduce a clause\b/iu.test(body);
  }
  return ['PAST_TENSE','THIRD_PERSON','SOURCE_LISTED_FORM'].includes(feature);
}
export function supportsSenseR1(s,feature,surface,{table=false,ownerForms=[]}={}){
  if(s.rawPos==='AUX'&&!['SPELLING_VARIANT','CONTRACTION'].includes(feature)&&!auxiliaryScope(s,feature,surface,ownerForms))return false;
  if(feature==='SOURCE_LISTED_FORM')return s.pos==='verb'&&!/only past|only plural|only imper|only inf|only cont/iu.test((s.labels??[]).map(l=>l.raw).join(' '))&&supportsSense(s,feature,surface);
  if(!['COMPARATIVE','SUPERLATIVE'].includes(feature))return supportsSense(s,feature,surface);
  if(!table||s.contentRole!=='INDEPENDENT'||!['adjective','adverb'].includes(s.pos))return false;
  const labels=(s.labels??[]).map(l=>l.raw).join(' ');
  if(/no compar|non-grad|not grad|only attrib|modal ADV|ADV cl|ADV prep|ADV adj|['’]a['’] ADJ/iu.test(labels))return false;
  const scalar=/\b(?:is|are|be|means) (?:large|small) (?:in|on)\b|\b(?:means|is|are) (?:of )?(?:a |very )?(?:high|low) (?:quality|standard|level)\b|\bto a (?:high|great) (?:standard|extent)\b|\b(?:is|are|be|means) (?:extremely|very|rather|quite) (?:large|small|gentle|soft|bright|dark)\b/iu.test(s.lexicalText??'');
  return /(?:^|-)GRADED(?:$|[-/])/u.test(s.rawPos??'')||!!s.gradeEvidence?.length||scalar;
}
export class RelationCrossIndex{
  constructor(){this.tables=new Map();this.pending=new Map();}
  add(source,result){
    for(const e of [...result.regions,...result.quarantinedRegions])if(e.componentOrder===0)for(const n of result.notes.filter(n=>n.kind==='EXPLICIT_FORM_TABLE'&&n.region===e.sectionOrder)){
      const key=literalKey(e.headword),items=this.tables.get(key)??[];items.push({componentKey:e.entryKey,sourceOrdinal:source.sourceOrdinal,sourceRecordHash:source.sourceRecordHash,sourceRange:n.sourceRange,forms:explicitForms(n.raw).map(literalKey),pos:[...new Set(e.senses.map(s=>s.pos))]});this.tables.set(key,items);
    }
    const notes=result.notes.filter(n=>n.requiresCrossEvidence);if(notes.length)this.pending.set(source.sourceOrdinal,notes);
  }
  missing(sourceOrdinal){return (this.pending.get(sourceOrdinal)??[]).filter(n=>!(this.tables.get(literalKey(n.target))??[]).some(t=>t.forms.includes(literalKey(n.surface))&&t.pos.includes(n.features.includes('PLURAL')?'noun':'verb')));}
}
