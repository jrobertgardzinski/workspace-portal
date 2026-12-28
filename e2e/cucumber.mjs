const common = {
  paths: ['features/*.feature'],
  import: ['support/*.mjs', 'steps/*.mjs'],
  format: ['progress'],
};

// These break something real on purpose, so they run only through
// ../e2e-saga-outage.sh (cucumber-js --profile outage): @outage stops and
// starts real compose containers and takes minutes to watch the saga
// capitulate; @undeletable-account makes security's database refuse to
// delete one account.
const BREAKS_SOMETHING_REAL = '@outage or @undeletable-account';

export default {
  ...common,
  tags: `not (${BREAKS_SOMETHING_REAL})`,
};

export const outage = {
  ...common,
  tags: BREAKS_SOMETHING_REAL,
};
