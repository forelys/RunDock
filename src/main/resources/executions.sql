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

CREATE TABLE IF NOT EXISTS rundock_workspace (
    workspace_id CHAR(36) PRIMARY KEY,
    attempt_id CHAR(36) NOT NULL UNIQUE,
    container_id CHAR(64),
    mode_name VARCHAR(16) NOT NULL,
    phase VARCHAR(16) NOT NULL,
    expires_ms BIGINT,
    maximum_ms BIGINT NOT NULL,
    INDEX open_phase (phase)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
