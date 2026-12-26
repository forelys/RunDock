CREATE TABLE IF NOT EXISTS rundock_execution (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id CHAR(36) NOT NULL UNIQUE,
    workspace_id CHAR(36) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    scenario VARCHAR(32) NOT NULL,
    state VARCHAR(16) NOT NULL,
    exit_code INT NULL,
    report JSON NULL,
    UNIQUE KEY request_once (workspace_id, request_id),
    INDEX history_order (workspace_id, seq)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
