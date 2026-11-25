exports.up = pgm => {
  pgm.sql('ALTER TABLE ai_run_projections ADD COLUMN access_version TEXT');
};

exports.down = pgm => {
  pgm.sql('ALTER TABLE ai_run_projections DROP COLUMN access_version');
};
