-- Link new coating-release proof events to their source-stage audit photos. Existing proofs need no backfill.
CREATE TABLE IF NOT EXISTS mes_coat_proof_photo (
    event_id BIGINT NOT NULL,
    photo_id BIGINT NOT NULL,
    PRIMARY KEY (event_id,photo_id),
    UNIQUE KEY uk_coat_proof_stage_photo (photo_id),
    CONSTRAINT fk_coat_proof_photo_event FOREIGN KEY (event_id) REFERENCES mes_coat_event (event_id),
    CONSTRAINT fk_coat_proof_photo_stage_photo FOREIGN KEY (photo_id) REFERENCES badge_order_stage_photo (photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
