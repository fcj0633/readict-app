export function experimentRules(experiment) {
  if (experiment === undefined) return 'col-extract-r4';
  if (experiment === 'e01') return 'col-extract-r4-e01';
  throw new Error('EXPERIMENT_UNSUPPORTED');
}
