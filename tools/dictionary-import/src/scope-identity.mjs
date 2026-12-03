import {classifyIdentity,describeSense} from './lexical-identity.mjs';
import {literalKey} from './references.mjs';

// Scope mode only. A role is grounded in the extracted paragraph and boundary,
// never in a query spelling or in the absence of a recognised relationship.
export function senseRole({body,zh,pos,rawPos,boundary,headword}) {
  const old=describeSense(body,headword);
  const relation=/^(?:(?:[A-Za-z][A-Za-z'’-]*\s+)?(?:is|are)\s+(?:the\s+)?|(?:the|a)\s+)?(?:plural(?: form)?|past tense(?: and past participle)?|past participle(?: form)?|present participle|comparative|superlative) of\b/iu;
  const contraction=/^(?:[A-Za-z][A-Za-z'’-]*\s+(?:is|are)\s+)?(?:(?:the|a|an)\s+)?(?:(?:usual spoken|contracted|shortened|negative|poetic)\s+)?(?:form|contraction) of\b/iu;
  const zhRelation=/^(?:\([A-Za-z][A-Za-z'’-]*\)|[A-Za-z][A-Za-z'’-]*)的(?:过去式|过去分词|现在分词|复数|比较级|最高级)/u;
  if(relation.test(body)||contraction.test(body)||zhRelation.test(zh)||/^(?:[A-Za-z][A-Za-z'’-]* is )?used to form the (?:comparative|superlative)/iu.test(body))
    return {contentRole:'RELATION_ONLY',ruleId:'SCOPE_EXPLICIT_RELATION',relation:old,displayEligible:true};
  if(/\b(?:past tense|past participle|present participle|plural form|comparative|superlative) of\b/iu.test(body)&&old.kind==='RELATION_STATEMENT'&&!/^You use\s+.+?\s+to\s+/iu.test(body))
    return {contentRole:'UNRESOLVED',ruleId:'SCOPE_MIXED_RELATION_CONTENT'};
  if(!boundary||!zh?.trim()||! /\p{Script=Han}/u.test(zh))return {contentRole:'UNRESOLVED',ruleId:'SCOPE_NO_DEFINITION_BOUNDARY'};
  const prefix=body.slice(0,body.indexOf(zh));
  // A complete bilingual lexical expansion (including abbreviations) has its
  // own definition boundary even when COL supplies no POS token. This grants
  // independence only; it proves no equivalence with a navigation target.
  if(/^[A-Za-z][A-Za-z'’-]*[.\s]*$/u.test(prefix))return {contentRole:'INDEPENDENT',ruleId:'SCOPE_BILINGUAL_LEXICAL_EXPANSION'};
  if(pos!=='unknown'||rawPos||/\p{Script=Han}/u.test(body[0]??'')||/[A-Za-z].*\s+[A-Za-z]/u.test(prefix))
    return {contentRole:'INDEPENDENT',ruleId:'SCOPE_SOURCE_DEFINITION_BOUNDARY'};
  return {contentRole:'UNRESOLVED',ruleId:'SCOPE_INDEPENDENCE_UNPROVEN'};
}

export function appendedNavigation(ref,sense,body) {
  return !ref.root&&!ref.conflict&&['SEE','SOURCE_REFERENCE'].includes(ref.kind)
    &&sense.contentRole==='INDEPENDENT'&&/\p{Script=Han}/u.test(body)&&/[A-Za-z].*\s+[A-Za-z]/u.test(body)
    &&! /\b(?:another name for|same as|spelling of|form of|contraction of|synonym of)\b/iu.test(body);
}

export function relationProof(surface,target,ref) {
  const proof=classifyIdentity({surface,target,...ref});
  // A root arrow is editorial punctuation, not part of the assertion grammar.
  const body=(ref.relationText??'').replace(/^→\s*/u,'');
  const anchored=classifyIdentity({surface,target,...ref,relationText:body});
  return anchored.category!=='UNKNOWN'?anchored:proof;
}

// These rules only classify a form already named by a source table. They do
// not generate candidates, guess a target, or provide lexical identity alone.
export function listedFeatures(surface,head) {
  const s=literalKey(surface),h=literalKey(head),out=[];
  const plural=s===h+'s'||s===h+'es'||h.endsWith('y')&&s===h.slice(0,-1)+'ies';
  if(plural)out.push('PLURAL','THIRD_PERSON');
  if(s===h+'ed'||s===h+'d'||h.endsWith('y')&&s===h.slice(0,-1)+'ied'||s===h+h.at(-1)+'ed')out.push('PAST_TENSE','PAST_PARTICIPLE');
  if(s===h+'ing'||h.endsWith('e')&&s===h.slice(0,-1)+'ing'||s===h+h.at(-1)+'ing'||h.endsWith('ie')&&s===h.slice(0,-2)+'ying')out.push('PRESENT_PARTICIPLE');
  if(s===h+'er'||s===h+'r'||h.endsWith('y')&&s===h.slice(0,-1)+'ier'||s===h+h.at(-1)+'er')out.push('COMPARATIVE');
  if(s===h+'est'||s===h+'st'||h.endsWith('y')&&s===h.slice(0,-1)+'iest'||s===h+h.at(-1)+'est')out.push('SUPERLATIVE');
  return out;
}
export function labelFeatures(label='') {
  if(/复数|plural/iu.test(label))return ['PLURAL'];
  if(/比较级|comparative/iu.test(label))return ['COMPARATIVE'];
  if(/最高级|superlative/iu.test(label))return ['SUPERLATIVE'];
  const out=[];
  if(/过去式|past tense/iu.test(label))out.push('PAST_TENSE');
  if(/过去分词|past participle/iu.test(label))out.push('PAST_PARTICIPLE');
  if(/现在分词|present participle/iu.test(label))out.push('PRESENT_PARTICIPLE');
  return out;
}
export function supportsSense(s,feature,surface) {
  if(s.contentRole!=='INDEPENDENT')return false;
  const labels=(s.labels??[]).map(l=>l.raw).join(' '),raw=s.rawPos??'';
  if(feature==='SPELLING_VARIANT'||feature==='CONTRACTION')return true;
  if(feature==='PLURAL')return s.pos==='noun'&&(/N-COUNT|N-VAR/u.test(raw)||raw==='N'||raw==='N-PLURAL'&&(s.lexicalText?.toLowerCase().match(/[a-z]+(?:['’-][a-z]+)*/gu)??[]).includes(surface.toLowerCase()));
  if(['COMPARATIVE','SUPERLATIVE'].includes(feature))return ['adjective','adverb'].includes(s.pos)&&! /no compar|non-grad|not grad/iu.test(labels)
    &&(/(?:^|-)GRADED(?:$|[-/])/u.test(raw)||(s.lexicalText?.toLowerCase().match(/[a-z]+(?:['’-][a-z]+)*/gu)??[]).includes(surface.toLowerCase()));
  if(s.pos!=='verb')return false;
  if(/only imper|only inf/iu.test(labels))return false;
  if(/only cont/iu.test(labels)&&feature!=='PRESENT_PARTICIPLE')return false;
  if(/no cont/iu.test(labels)&&feature==='PRESENT_PARTICIPLE')return false;
  if(feature==='THIRD_PERSON'&&/only past|only plural/iu.test(labels))return false;
  return true;
}
