-- What became of the account, as identity says it: GONE or STAYS. NULL while nobody knows yet. The
-- hidden content is destroyed or given back only once this is known.
ALTER TABLE offboarding_sagas ADD COLUMN account_fate VARCHAR(10);

-- Cases finished before this column had their content commanded the old way: completed ones to be
-- destroyed, compensated ones to be given back. That is their fate.
UPDATE offboarding_sagas SET account_fate = 'GONE' WHERE state = 'COMPLETED';
UPDATE offboarding_sagas SET account_fate = 'STAYS' WHERE state = 'COMPENSATED';
