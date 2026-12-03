// These classifications are experimental evidence, not formal relation enums.
import {literalKey} from './references.mjs';
const quote=s=>s.replace(/[.*+?^${}()|[\]\\]/gu,'\\$&');
export function classifyIdentity({surface,target,relationText='',kind='',scope='',ownerHeadword=surface}){
  const s=literalKey(surface),t=literalKey(target),owner=literalKey(ownerHeadword??surface),body=relationText.trim();
  const result=(category,ruleId,extra={})=>({category,ruleId,identityProven:false,...extra});
  if(scope==='PHRASE_NAVIGATION'||scope==='OPTIONAL_REFERENCE'||/^(?:SEE_ALSO|COMPARE)$/u.test(kind))return result('NAVIGATION','E03_NON_IDENTITY_REFERENCE');
  // A relation must name its actual target and have an editorial grammar, not just a tag.
  const targetWord=new RegExp('(?:^|[^A-Za-z])'+quote(target)+'(?=$|[^A-Za-z])','iu');
  const inf=body.match(/^(?:(?:[A-Za-z][A-Za-z'’-]*\s+)?(?:is|are)\s+(?:the\s+)?|(?:the|a)\s+)?(plural(?: form)?|past tense(?: and past participle)?|past participle(?: form)?|present participle|comparative|superlative) of\s+([A-Za-z][A-Za-z'’-]*)(?=[\s.;,]|$)/iu);
  if(inf && literalKey(inf[2])===t){const pos=/plural/iu.test(inf[1])?'noun':/comparative|superlative/iu.test(inf[1])?null:'verb';return result(s===t?'SAME_FORM_INFLECTION':'INFLECTION','E03_EXPLICIT_RELATION_GRAMMAR',{identityProven:true,pos,relationLabel:inf[1]});}
  const zh=new RegExp('^'+quote(target)+'的(过去式(?:及过去分词)?|过去分词|现在分词|复数|比较级|最高级)(?:[。；;.]|$|\\s*→)','u');
  const z=body.match(zh);if(z)return result(s===t?'SAME_FORM_INFLECTION':'INFLECTION','E03_EXPLICIT_ZH_RELATION',{identityProven:true,pos:/复数/u.test(z[1])?'noun':/比较级|最高级/u.test(z[1])?null:'verb',relationLabel:z[1]});
  if(targetWord.test(body)&&/\b(?:(?:contracted|shortened|negative|usual spoken) form of|contraction of)\b/iu.test(body))return result('CONTRACTION','E03_CONTRACTION_REQUIRES_CONTRACT');
  if(targetWord.test(body)&&/\b(?:another|alternative|variant) spelling of\b/iu.test(body))return result('SPELLING_VARIANT','E03_EXPLICIT_SPELLING_REQUIRES_CONTRACT');
  if(targetWord.test(body)&&/\b(?:another name for|less common term for|obsolete word for|synonym of)\b/iu.test(body))return result('SYNONYM','E03_SEMANTIC_EQUIVALENCE_NOT_IDENTITY');
  if(targetWord.test(body)&&/\b(?:adverb|adjective|noun) (?:derived|formed) from\b/iu.test(body))return result('DERIVATION','E03_DERIVED_LEMMA_INDEPENDENT');
  if(scope==='ROOT_REDIRECT'&&body.includes('→')&&/\s/u.test(target))return result('NAVIGATION','E03_PHRASE_DESTINATION_NOT_LEMMA');
  // Identical raw/declared lexical spelling is allowed; a different query spelling is not.
  if(s===t&&owner===t)return result('EXACT_IDENTITY','E03_EXACT_LITERAL_IDENTITY',{identityProven:true});
  return result('UNKNOWN','E03_IDENTITY_EVIDENCE_INSUFFICIENT');
}
export function describeSense(body,headword){
  const match=body.match(/\b(?:plural(?: form)?|past tense(?: and past participle)?|past participle(?: form)?|present participle|comparative|superlative) of\s+([A-Za-z][A-Za-z'’-]*)(?=[\s.;,]|$)/iu);
  let identity=match?classifyIdentity({surface:headword,target:match[1],relationText:body}):null;
  const contraction=body.match(/\b(?:usual spoken|contracted|shortened) form of\s+["“]?([A-Za-z][A-Za-z'’-]*)/iu);
  if(!identity&&contraction)identity={category:'CONTRACTION',ruleId:'E03_EXPLICIT_SPOKEN_FORM',identityProven:false,target:contraction[1]};
  if(!identity)return {kind:'INDEPENDENT_CONTENT',category:'UNCLASSIFIED_LEXICAL_CONTENT',ruleId:'E03_PRESERVE_SOURCE_SENSE'};
  if(match)identity.target=match[1];
  const mismatch=/past participle of/iu.test(body)&&/的过去式(?:[。.;]|$)/u.test(body)&&!/过去分词/u.test(body);
  return {kind:'RELATION_STATEMENT',...identity,...(mismatch?{sourceConflict:true,identityProven:false,ruleId:'E03_SOURCE_RELATION_TEXT_CONFLICT'}:{})};
}
