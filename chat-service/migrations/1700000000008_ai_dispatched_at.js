exports.up = pgm => {
  pgm.sql('ALTER TABLE ai_run_projections ADD COLUMN dispatched_at TIMESTAMPTZ');
};

exports.down = pgm => {
  pgm.sql('ALTER TABLE ai_run_projections DROP COLUMN dispatched_at');
};
