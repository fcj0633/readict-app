export function experimentRules(experiment) {
  if (experiment === 'e01-e02-e03-scope-r1') return 'col-extract-r5-identity-scope-2-dev1-r1';
  if (experiment === 'e01-e02-e03-scope-r1-partial') return 'col-extract-r5-identity-scope-2-dev1-r1-partial';
  if (experiment === 'e01-e02-e03-scope') return 'col-extract-r5-identity-scope-1-dev1';
  if (experiment === undefined) return 'col-extract-r4';
  if (experiment === 'e01') return 'col-extract-r4-e01';
  if (experiment === 'e02') return 'col-extract-r4-e02';
  if (experiment === 'e01-e02') return 'col-extract-r4-e01-e02';
  if (experiment === 'e03') return 'col-extract-r4-e03';
  if (experiment === 'e01-e02-e03') return 'col-extract-r4-e01-e02-e03';
  throw new Error('EXPERIMENT_UNSUPPORTED');
}
export const hasExperiment = (experiment, feature) => experiment?.split('-').includes(feature) ?? false;
