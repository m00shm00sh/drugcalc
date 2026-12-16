-- JSON shape:
--   [{"name": ..., "variant": ..., "half_life_secs": ..., "pct_active": ..., "note": ...,
--     "t_cmax_secs": ...}]
CREATE OR REPLACE FUNCTION put_compounds(compounds_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    INSERT INTO compounds (name, variant, half_life_secs, pct_active, note, t_cmax_secs)
    SELECT name, variant, half_life_secs, pct_active, note, COALESCE(t_cmax_secs, 0)
    FROM jsonb_to_recordset(compounds_json::jsonb) AS c(
        name text,
        variant text,
        half_life_secs integer,
        pct_active double precision,
        note text,
        t_cmax_secs integer
    )
    ON CONFLICT (name, variant) DO UPDATE
    SET half_life_secs = EXCLUDED.half_life_secs,
        pct_active = EXCLUDED.pct_active,
        note = EXCLUDED.note,
        t_cmax_secs = EXCLUDED.t_cmax_secs,
        updated = NULL;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;

-- JSON shape:
--   [{"name": ..., "variant": ..., "half_life_secs"?: ..., "pct_active"?: ..., "note"?: ...,
--     "t_cmax_secs"?: ...}]
CREATE OR REPLACE FUNCTION update_compounds(updates_json text)
RETURNS boolean AS $$
DECLARE
    affected integer;
BEGIN
    UPDATE compounds c
    SET half_life_secs = COALESCE(u.half_life_secs, c.half_life_secs),
        pct_active = COALESCE(u.pct_active, c.pct_active),
        note = COALESCE(u.note, c.note),
        t_cmax_secs = COALESCE(u.t_cmax_secs, c.t_cmax_secs),
        updated = NULL
    FROM jsonb_to_recordset(updates_json::jsonb) AS u(
        name text,
        variant text,
        half_life_secs integer,
        pct_active double precision,
        note text,
        t_cmax_secs integer
    )
    WHERE c.name = u.name AND c.variant = u.variant;
    GET DIAGNOSTICS affected = ROW_COUNT;
    RETURN affected > 0;
END;
$$ LANGUAGE plpgsql;
