-- Drop indexes whose leading columns are already covered by the table's primary key:
--   compounds_name  -> PRIMARY KEY (name, variant)
--   bc_name_idx     -> PRIMARY KEY (blend_name, component_compound, component_variant)
--   fi_name_idx     -> PRIMARY KEY (freq_name, interval_secs, item_index)
DROP INDEX IF EXISTS compounds_name;
DROP INDEX IF EXISTS bc_name_idx;
DROP INDEX IF EXISTS fi_name_idx;
