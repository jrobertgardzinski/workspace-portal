// TAGS narrows the run: a deployment without separate services takes TAGS='not @microservices'
export default {
  paths: ['e2e/features/*.feature'],
  import: ['e2e/support/*.mjs', 'e2e/steps/*.mjs'],
  format: ['progress'],
  tags: process.env.TAGS ?? '',
};
