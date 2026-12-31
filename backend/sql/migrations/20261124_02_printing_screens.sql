SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_screen (
    screen_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    root_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    path_key CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    relative_path VARCHAR(1024) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    sha256 CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version_no INT UNSIGNED NOT NULL,
    size_bytes BIGINT NOT NULL,
    modified_millis BIGINT NOT NULL,
    preview_kind VARCHAR(12) NOT NULL,
    page_count INT UNSIGNED NOT NULL DEFAULT 0,
    design_no VARCHAR(128) COLLATE utf8mb4_bin NULL,
    color_key VARCHAR(128) COLLATE utf8mb4_bin NULL,
    active TINYINT(1) NOT NULL DEFAULT 1,
    live_path CHAR(64) CHARACTER SET ascii COLLATE ascii_bin
        GENERATED ALWAYS AS (IF(active=1,path_key,NULL)) STORED,
    indexed_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_print_screen_bytes(path_key,sha256),
    UNIQUE KEY uk_print_screen_version(path_key,version_no),
    UNIQUE KEY uk_print_screen_live(live_path),
    KEY idx_print_screen_match(root_key,active,design_no,color_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mes_print_task_screen (
    task_id BIGINT NOT NULL,
    screen_id BIGINT NOT NULL,
    linked_by BIGINT NULL,
    linked_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (task_id,screen_id),
    CONSTRAINT fk_print_screen_task FOREIGN KEY (task_id) REFERENCES mes_print_task(task_id),
    CONSTRAINT fk_print_screen_version FOREIGN KEY (screen_id) REFERENCES mes_print_screen(screen_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
