-- PostgreSQL function definitions for the one-to-many and per-entity bulk operations.
-- Kept separate from V001/V002 because jOOQ's DDL parser cannot read procedural code.
--
-- Parameters that carry collections are JSON text rather than PostgreSQL arrays so that the
-- application only has to build a single value per collection. The functions cast the text to
-- jsonb internally.
--
-- The put_* and delete_* functions are intentionally separate. Transactional ordering and the
-- decision to skip empty entity sets stay in JooqDataSource, where the old batching logic lived.

-- One-to-many reads.

-- Return one row per blend instead of one row per component. The JSON array preserves the
-- compound/variant/dose tuple, so callers do not need to group ordered rows themselves.
CREATE OR REPLACE FUNCTION get_blends(blend_names text)
RETURNS TABLE(blend_name text, blend_note text, components text) AS $$
BEGIN
    RETURN QUERY
    SELECT
        b.name::text AS blend_name,
        b.note::text AS blend_note,
        jsonb_agg(
            jsonb_build_object(
                'compound', bc.component_compound,
                'variant', bc.component_variant,
                'dose', bc.component_dose
            )
            ORDER BY bc.component_compound, bc.component_variant
        )::text AS components
    FROM blends b
    JOIN blend_components bc ON bc.blend_name = b.name
    WHERE b.name IN (SELECT jsonb_array_elements_text(blend_names::jsonb))
    GROUP BY b.name, b.note;
END;
$$ LANGUAGE plpgsql STABLE;

-- Return one row per frequency with the item list aggregated in item_index order.
CREATE OR REPLACE FUNCTION get_frequencies(frequency_names text)
RETURNS TABLE(freq_name text, intervals text) AS $$
BEGIN
    RETURN QUERY
    SELECT
        f.name::text AS freq_name,
        jsonb_agg(fi.interval_secs ORDER BY fi.item_index)::text AS intervals
    FROM frequencies f
    JOIN frequencies_items fi ON fi.freq_name = f.name
    WHERE f.name IN (SELECT jsonb_array_elements_text(frequency_names::jsonb))
    GROUP BY f.name;
END;
$$ LANGUAGE plpgsql STABLE;

-- Per-entity bulk writes.

-- JSON shape:
--   [{"name": ..., "variant": ..., "half_life_secs": ..., "pct_active": ..., "note": ...}]
CREATE OR REPLACE FUNCTION put_compounds(compounds_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    INSERT INTO compounds (name, variant, half_life_secs, pct_active, note)
    SELECT name, variant, half_life_secs, pct_active, note
    FROM jsonb_to_recordset(compounds_json::jsonb) AS c(
        name text,
        variant text,
        half_life_secs integer,
        pct_active double precision,
        note text
    )
    ON CONFLICT (name, variant) DO UPDATE
    SET half_life_secs = EXCLUDED.half_life_secs,
        pct_active = EXCLUDED.pct_active,
        note = EXCLUDED.note,
        updated = NULL;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- JSON shape:
--   [{"name": ..., "note": ...,
--     "components": [{"compound": ..., "variant": ..., "dose": ...}]}]
CREATE OR REPLACE FUNCTION put_blends(blends_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    IF EXISTS (
        SELECT 1
        FROM jsonb_array_elements(blends_json::jsonb) AS b
        WHERE jsonb_array_length(COALESCE(b.value->'components', '[]'::jsonb)) < 2
    ) THEN
        RAISE EXCEPTION '2+ components required' USING ERRCODE = '23514';
    END IF;

    -- Parent first: components reference it, and child triggers then have nothing to bump.
    INSERT INTO blends (name, note)
    SELECT b.name, COALESCE(b.note, '')
    FROM jsonb_to_recordset(blends_json::jsonb) AS b(name text, note text)
    ON CONFLICT (name) DO UPDATE
    SET note = EXCLUDED.note,
        updated = NULL;
    GET DIAGNOSTICS affected = ROW_COUNT;

    DELETE FROM blend_components bc
    USING jsonb_array_elements(blends_json::jsonb) AS b
    WHERE bc.blend_name = b.value->>'name';

    INSERT INTO blend_components (blend_name, component_compound, component_variant, component_dose)
    SELECT
        b.value->>'name',
        c.value->>'compound',
        c.value->>'variant',
        (c.value->>'dose')::double precision
    FROM jsonb_array_elements(blends_json::jsonb) AS b
    CROSS JOIN LATERAL jsonb_array_elements(b.value->'components') AS c;

    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- JSON shape:
--   [{"name": ..., "items": [interval_secs, ...]}]
CREATE OR REPLACE FUNCTION put_frequencies(frequencies_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    IF EXISTS (
        SELECT 1
        FROM jsonb_array_elements(frequencies_json::jsonb) AS f
        WHERE jsonb_array_length(COALESCE(f.value->'items', '[]'::jsonb)) < 1
    ) THEN
        RAISE EXCEPTION '1+ frequency items required' USING ERRCODE = '23514';
    END IF;

    INSERT INTO frequencies (name)
    SELECT f.name
    FROM jsonb_to_recordset(frequencies_json::jsonb) AS f(name text)
    ON CONFLICT (name) DO UPDATE
    SET updated = NULL;
    GET DIAGNOSTICS affected = ROW_COUNT;

    DELETE FROM frequencies_items fi
    USING jsonb_array_elements(frequencies_json::jsonb) AS f
    WHERE fi.freq_name = f.value->>'name';

    INSERT INTO frequencies_items (freq_name, interval_secs, item_index)
    SELECT
        f.value->>'name',
        (i.value)::integer,
        (i.ordinality - 1)::integer
    FROM jsonb_array_elements(frequencies_json::jsonb) AS f
    CROSS JOIN LATERAL jsonb_array_elements(f.value->'items')
        WITH ORDINALITY AS i(value, ordinality);

    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- Update an arbitrary subset of compound fields, in one statement.
--
-- JSON shape:
--   [{"name": ..., "variant": ..., "half_life_secs"?: ..., "pct_active"?: ..., "note"?: ...}]
--
-- A missing field is NULL after jsonb_to_recordset and therefore leaves the column unchanged.
CREATE OR REPLACE FUNCTION update_compounds(updates_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    UPDATE compounds c
    SET half_life_secs = COALESCE(u.half_life_secs, c.half_life_secs),
        pct_active = COALESCE(u.pct_active, c.pct_active),
        note = COALESCE(u.note, c.note),
        updated = NULL
    FROM jsonb_to_recordset(updates_json::jsonb) AS u(
        name text,
        variant text,
        half_life_secs integer,
        pct_active double precision,
        note text
    )
    WHERE c.name = u.name AND c.variant = u.variant;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- JSON shape: [{"name": ..., "variant": ...}]
-- all_variant_compounds_json shape: ["name", ...]
CREATE OR REPLACE FUNCTION delete_compounds(
    compounds_json text,
    all_variant_compounds_json text,
    delete_all boolean
) RETURNS boolean AS $$
DECLARE
    affected integer;
    changed boolean := false;
BEGIN
    IF delete_all THEN
        DELETE FROM compounds;
        GET DIAGNOSTICS affected = ROW_COUNT;
        changed := changed OR affected > 0;
    ELSE
        DELETE FROM compounds c
        WHERE (c.name, c.variant) IN (
            SELECT x.value->>'name', x.value->>'variant'
            FROM jsonb_array_elements(compounds_json::jsonb) AS x
        );
        GET DIAGNOSTICS affected = ROW_COUNT;
        changed := changed OR affected > 0;

        DELETE FROM compounds c
        WHERE c.name IN (SELECT jsonb_array_elements_text(all_variant_compounds_json::jsonb));
        GET DIAGNOSTICS affected = ROW_COUNT;
        changed := changed OR affected > 0;
    END IF;
    RETURN changed;
END;
$$ LANGUAGE plpgsql;

-- JSON shape: ["name", ...]
CREATE OR REPLACE FUNCTION delete_blends(blends_json text, delete_all boolean)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    IF delete_all THEN
        DELETE FROM blends;
    ELSE
        DELETE FROM blends
        WHERE name IN (SELECT jsonb_array_elements_text(blends_json::jsonb));
    END IF;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- JSON shape: ["name", ...]
CREATE OR REPLACE FUNCTION delete_frequencies(frequencies_json text, delete_all boolean)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    IF delete_all THEN
        DELETE FROM frequencies;
    ELSE
        DELETE FROM frequencies
        WHERE name IN (SELECT jsonb_array_elements_text(frequencies_json::jsonb));
    END IF;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- Audit timestamp triggers.
--
-- A child change should make its parent show up in the "created or updated after" queries.
-- Statement-level transition tables keep this to one parent UPDATE per statement rather than one
-- per changed child row.

CREATE OR REPLACE FUNCTION touch_blends_from_components() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE blends b
        SET updated = CURRENT_TIMESTAMP
        WHERE b.name IN (SELECT DISTINCT blend_name FROM new_rows)
          AND b.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE blends b
        SET updated = CURRENT_TIMESTAMP
        WHERE b.name IN (SELECT DISTINCT blend_name FROM old_rows)
          AND b.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    ELSE
        UPDATE blends b
        SET updated = CURRENT_TIMESTAMP
        WHERE b.name IN (
            SELECT DISTINCT blend_name FROM new_rows
            UNION
            SELECT DISTINCT blend_name FROM old_rows
        )
          AND b.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER blend_components_touch_insert
    AFTER INSERT ON blend_components
    REFERENCING NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_blends_from_components();

CREATE TRIGGER blend_components_touch_delete
    AFTER DELETE ON blend_components
    REFERENCING OLD TABLE AS old_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_blends_from_components();

CREATE TRIGGER blend_components_touch_update
    AFTER UPDATE ON blend_components
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_blends_from_components();

CREATE OR REPLACE FUNCTION touch_frequencies_from_items() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        UPDATE frequencies f
        SET updated = CURRENT_TIMESTAMP
        WHERE f.name IN (SELECT DISTINCT freq_name FROM new_rows)
          AND f.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    ELSIF TG_OP = 'DELETE' THEN
        UPDATE frequencies f
        SET updated = CURRENT_TIMESTAMP
        WHERE f.name IN (SELECT DISTINCT freq_name FROM old_rows)
          AND f.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    ELSE
        UPDATE frequencies f
        SET updated = CURRENT_TIMESTAMP
        WHERE f.name IN (
            SELECT DISTINCT freq_name FROM new_rows
            UNION
            SELECT DISTINCT freq_name FROM old_rows
        )
          AND f.updated IS DISTINCT FROM CURRENT_TIMESTAMP;
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER frequencies_items_touch_insert
    AFTER INSERT ON frequencies_items
    REFERENCING NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_frequencies_from_items();

CREATE TRIGGER frequencies_items_touch_delete
    AFTER DELETE ON frequencies_items
    REFERENCING OLD TABLE AS old_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_frequencies_from_items();

CREATE TRIGGER frequencies_items_touch_update
    AFTER UPDATE ON frequencies_items
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION touch_frequencies_from_items();
