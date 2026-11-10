exports.up = pgm => {
  pgm.sql(`
    CREATE TABLE chat_quick_replies (
      id UUID PRIMARY KEY,
      user_id VARCHAR(64) NOT NULL,
      role VARCHAR(16) NOT NULL CHECK (role IN ('VENDOR', 'ORGANIZER')),
      shortcut VARCHAR(32) NOT NULL CHECK (shortcut ~ '^[a-z0-9][a-z0-9_-]{1,31}$'),
      title VARCHAR(120) NOT NULL,
      body TEXT NOT NULL,
      sort_order INTEGER NOT NULL DEFAULT 0,
      created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
      UNIQUE (user_id, shortcut)
    );
    CREATE INDEX chat_quick_replies_user_idx ON chat_quick_replies (user_id, sort_order ASC, created_at ASC);

    CREATE TABLE chat_auto_away_settings (
      user_id VARCHAR(64) PRIMARY KEY,
      role VARCHAR(16) NOT NULL CHECK (role IN ('VENDOR', 'ORGANIZER')),
      enabled BOOLEAN NOT NULL DEFAULT FALSE,
      schedule_enabled BOOLEAN NOT NULL DEFAULT FALSE,
      start_time VARCHAR(5) NOT NULL DEFAULT '22:00',
      end_time VARCHAR(5) NOT NULL DEFAULT '07:30',
      timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Ho_Chi_Minh',
      message_body TEXT NOT NULL,
      updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
    );
  `);
};

exports.down = pgm => {
  pgm.sql(`
    DROP TABLE IF EXISTS chat_auto_away_settings, chat_quick_replies;
  `);
};

