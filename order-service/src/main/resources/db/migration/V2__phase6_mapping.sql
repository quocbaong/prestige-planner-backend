CREATE TABLE IF NOT EXISTS phase6_id_mapping (
 source_table VARCHAR(80) NOT NULL, source_id UUID PRIMARY KEY, destination_table VARCHAR(80) NOT NULL,
 destination_id UUID NOT NULL, checkpoint_key VARCHAR(150) NOT NULL
);
ALTER TABLE registration_items ADD CONSTRAINT uq_registration_item_type UNIQUE(registration_id,ticket_type_id);
