-- Bind private stage photos to the exact stamping inspection batch before review.
CREATE TABLE IF NOT EXISTS mes_stamping_inspection_photo (
    photo_id BIGINT NOT NULL PRIMARY KEY,
    batch_no VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
    CONSTRAINT fk_stamping_inspection_photo FOREIGN KEY (photo_id)
        REFERENCES badge_order_stage_photo(photo_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
