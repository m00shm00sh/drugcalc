ALTER TABLE compounds ADD COLUMN t_cmax_secs INTEGER NOT NULL DEFAULT 0;
ALTER TABLE compounds ADD CONSTRAINT c_tcmax_range CHECK (t_cmax_secs >= 0);
