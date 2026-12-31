CREATE TABLE IF NOT EXISTS mes_coat_unmatched_arrival (
    review_id BIGINT NOT NULL PRIMARY KEY,
    quantity INT NOT NULL,
    location VARCHAR(120) NOT NULL,
    actual_at DATETIME NOT NULL,
    FOREIGN KEY (review_id) REFERENCES mes_plating_scan_review(review_id),
    CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
