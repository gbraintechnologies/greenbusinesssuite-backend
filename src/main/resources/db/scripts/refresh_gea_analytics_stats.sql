-- Refresh GEA analytics aggregates (run after loading gea_program_record).
-- Distinct business identity = phone when present, else per-row id.
-- Breakdowns use one attribute set per business so category sums match the total.
-- Region labels are normalized; GhanaPost GPS codes are not treated as regions.

BEGIN;

CREATE OR REPLACE FUNCTION gea_clean_region(raw text)
RETURNS text
LANGUAGE plpgsql
IMMUTABLE
AS $$
DECLARE
    v text;
    key text;
BEGIN
    IF raw IS NULL THEN
        RETURN NULL;
    END IF;
    v := btrim(raw);
    IF v = '' OR v ~ '[0-9]' THEN
        RETURN NULL;
    END IF;
    v := regexp_replace(v, '\s+region\s*$', '', 'i');
    v := regexp_replace(v, '[[:space:]]+', ' ', 'g');
    key := lower(replace(replace(v, '-', ''), ' ', ''));
    IF key IN ('greateraccra', 'accra') THEN
        RETURN 'Greater Accra';
    ELSIF key IN ('savanna', 'savannah') THEN
        RETURN 'Savannah';
    ELSIF key = 'uppereast' THEN
        RETURN 'Upper East';
    ELSIF key = 'upperwest' THEN
        RETURN 'Upper West';
    ELSIF key IN ('northeast', 'northereast') THEN
        RETURN 'North East';
    ELSIF key = 'bonoeast' THEN
        RETURN 'Bono East';
    ELSIF key = 'westernnorth' THEN
        RETURN 'Western North';
    ELSIF key = 'brongahafo' THEN
        RETURN 'Bono';
    ELSIF key = 'ashanti' THEN
        RETURN 'Ashanti';
    ELSIF key = 'ahafo' THEN
        RETURN 'Ahafo';
    ELSIF key = 'bono' THEN
        RETURN 'Bono';
    ELSIF key = 'central' THEN
        RETURN 'Central';
    ELSIF key = 'eastern' THEN
        RETURN 'Eastern';
    ELSIF key = 'northern' THEN
        RETURN 'Northern';
    ELSIF key = 'oti' THEN
        RETURN 'Oti';
    ELSIF key = 'volta' THEN
        RETURN 'Volta';
    ELSIF key = 'western' THEN
        RETURN 'Western';
    END IF;
    RETURN initcap(v);
END;
$$;

CREATE TEMP TABLE _gea_biz ON COMMIT DROP AS
SELECT
    id,
    program_id,
    record_type,
    COALESCE(NULLIF(BTRIM(phone), ''), 'id:' || id::text) AS biz_id,
    COALESCE(BTRIM(external_key), '') AS external_key,
    NULLIF(BTRIM(gender), '') AS gender,
    gea_clean_region(region) AS region,
    NULLIF(BTRIM(sector), '') AS sector,
    registered,
    disability,
    NULLIF(BTRIM(age_band), '') AS age_band,
    NULLIF(BTRIM(literacy), '') AS literacy,
    approved_amount
FROM gea_program_record;

CREATE INDEX ON _gea_biz (record_type, program_id);
CREATE INDEX ON _gea_biz (biz_id);

-- One attribute row per business inside a program.
CREATE TEMP TABLE _gea_program ON COMMIT DROP AS
SELECT DISTINCT ON (record_type, program_id, biz_id)
    id, program_id, record_type, biz_id, external_key, gender, region, sector,
    registered, disability, age_band, literacy, approved_amount
FROM _gea_biz
ORDER BY record_type, program_id, biz_id,
    (gender IS NOT NULL) DESC,
    (region IS NOT NULL) DESC,
    (registered IS NOT NULL) DESC,
    id DESC;

-- One attribute row per business inside a record type ("all programs").
CREATE TEMP TABLE _gea_type ON COMMIT DROP AS
SELECT DISTINCT ON (record_type, biz_id)
    id, program_id, record_type, biz_id, external_key, gender, region, sector,
    registered, disability, age_band, literacy, approved_amount
FROM _gea_program
ORDER BY record_type, biz_id,
    (gender IS NOT NULL) DESC,
    (region IS NOT NULL) DESC,
    (registered IS NOT NULL) DESC,
    id DESC;

-- General businesses span loan/grant and business records.
CREATE TEMP TABLE _gea_general ON COMMIT DROP AS
SELECT DISTINCT ON (biz_id)
    id, program_id, record_type, biz_id, external_key, gender, region, sector,
    registered, disability, age_band, literacy, approved_amount
FROM _gea_type
WHERE record_type IN ('loan_grant', 'business')
ORDER BY biz_id,
    (gender IS NOT NULL) DESC,
    (region IS NOT NULL) DESC,
    (registered IS NOT NULL) DESC,
    id DESC;

TRUNCATE gea_analytics_stat;

-- GENERAL (loan_grant + business)
INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'total', '', COUNT(DISTINCT biz_id)::numeric
FROM _gea_general;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'registered',
       CASE WHEN registered IS TRUE THEN 'Registered'
            WHEN registered IS FALSE THEN 'Non-registered'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'gender', COALESCE(gender, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'region', region, COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
WHERE region IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'sector', sector, COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
WHERE sector IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'disability',
       CASE WHEN disability IS TRUE THEN 'With disability'
            WHEN disability IS FALSE THEN 'Without disability'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'age', COALESCE(age_band, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'general', 'all', 'literacy', COALESCE(literacy, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_general
GROUP BY 4;

-- LOAN / GRANT — all + per program
INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'total', '', COUNT(DISTINCT biz_id)::numeric
FROM _gea_biz WHERE record_type = 'loan_grant';

-- Total disbursed (all): exclude summary rows, outliers, Ernest v2 duplicate,
-- application pipelines that have disbursed/beneficiary siblings, and finalists.
INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'disbursed', '', COALESCE(SUM(approved_amount), 0)
FROM _gea_biz
WHERE record_type = 'loan_grant'
  AND approved_amount IS NOT NULL
  AND approved_amount > 0
  AND approved_amount < 1000000
  AND external_key !~* '^(total|grand total|sum)$'
  AND program_id NOT IN ('ernest_v2', 'nkosuo', 'capbuss', 'ice_regional');

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'total', '', COUNT(DISTINCT biz_id)::numeric
FROM _gea_biz WHERE record_type = 'loan_grant'
GROUP BY program_id;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'disbursed', '', COALESCE(SUM(approved_amount), 0)
FROM _gea_biz
WHERE record_type = 'loan_grant'
  AND approved_amount IS NOT NULL
  AND approved_amount > 0
  AND approved_amount < 1000000
  AND external_key !~* '^(total|grand total|sum)$'
GROUP BY program_id;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'registered',
       CASE WHEN registered IS TRUE THEN 'Registered'
            WHEN registered IS FALSE THEN 'Non-registered'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'registered',
       CASE WHEN registered IS TRUE THEN 'Registered'
            WHEN registered IS FALSE THEN 'Non-registered'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'gender', COALESCE(gender, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'gender', COALESCE(gender, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'region', region, COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant' AND region IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'region', region, COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant' AND region IS NOT NULL
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'sector', sector, COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant' AND sector IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'sector', sector, COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant' AND sector IS NOT NULL
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'disability',
       CASE WHEN disability IS TRUE THEN 'With disability'
            WHEN disability IS FALSE THEN 'Without disability'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'disability',
       CASE WHEN disability IS TRUE THEN 'With disability'
            WHEN disability IS FALSE THEN 'Without disability'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', 'all', 'age', COALESCE(age_band, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'loan_grant'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'loan_grant', program_id, 'age', COALESCE(age_band, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'loan_grant'
GROUP BY program_id, 4;

-- TRAINING — all + per program
INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'total', '', COUNT(DISTINCT biz_id)::numeric
FROM _gea_biz WHERE record_type = 'training';

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'total', '', COUNT(DISTINCT biz_id)::numeric
FROM _gea_biz WHERE record_type = 'training'
GROUP BY program_id;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'registered',
       CASE WHEN registered IS TRUE THEN 'Registered'
            WHEN registered IS FALSE THEN 'Non-registered'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'registered',
       CASE WHEN registered IS TRUE THEN 'Registered'
            WHEN registered IS FALSE THEN 'Non-registered'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'gender', COALESCE(gender, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'gender', COALESCE(gender, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'region', region, COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training' AND region IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'region', region, COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training' AND region IS NOT NULL
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'sector', sector, COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training' AND sector IS NOT NULL
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'sector', sector, COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training' AND sector IS NOT NULL
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'disability',
       CASE WHEN disability IS TRUE THEN 'With disability'
            WHEN disability IS FALSE THEN 'Without disability'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'disability',
       CASE WHEN disability IS TRUE THEN 'With disability'
            WHEN disability IS FALSE THEN 'Without disability'
            ELSE 'Other / undisclosed' END,
       COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training'
GROUP BY program_id, 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', 'all', 'age', COALESCE(age_band, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_type WHERE record_type = 'training'
GROUP BY 4;

INSERT INTO gea_analytics_stat (scope, program_id, dimension, name, value)
SELECT 'training', program_id, 'age', COALESCE(age_band, 'Other / undisclosed'), COUNT(DISTINCT biz_id)::numeric
FROM _gea_program WHERE record_type = 'training'
GROUP BY program_id, 4;

COMMIT;

SELECT scope, program_id, dimension, COUNT(*) AS rows
FROM gea_analytics_stat
GROUP BY 1, 2, 3
ORDER BY 1, 2, 3
LIMIT 50;
