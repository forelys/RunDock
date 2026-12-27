CREATE TABLE IF NOT EXISTS rundock_execution (
    seq BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id CHAR(36) NOT NULL UNIQUE,
    workspace_id CHAR(36) NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    scenario VARCHAR(32) NOT NULL,
    source_version INT NULL,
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
    exercise VARCHAR(32) NOT NULL DEFAULT 'ALLOCATION',
    mode_name VARCHAR(16) NOT NULL,
    phase VARCHAR(16) NOT NULL,
    expires_ms BIGINT,
    maximum_ms BIGINT NOT NULL,
    INDEX open_phase (phase)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE IF NOT EXISTS rundock_patch (
    workspace_id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    expr VARCHAR(96) NOT NULL,
    PRIMARY KEY(workspace_id,revision),
    UNIQUE KEY patch_once(workspace_id,request_id)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE IF NOT EXISTS rundock_freeze (
    workspace_id CHAR(36) PRIMARY KEY,
    revision INT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE IF NOT EXISTS rundock_project (
    workspace_id CHAR(36) NOT NULL,
    revision INT NOT NULL,
    request_id VARCHAR(64) NOT NULL,
    edits TEXT NOT NULL,
    changed_files TEXT NOT NULL,
    PRIMARY KEY(workspace_id,revision),
    UNIQUE KEY project_once(workspace_id,request_id)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE IF NOT EXISTS rundock_warm (
    resource_id CHAR(36) PRIMARY KEY,
    attempt_id CHAR(36) NOT NULL UNIQUE,
    container_id CHAR(64),
    project BOOLEAN NOT NULL,
    phase VARCHAR(16) NOT NULL,
    expires_ms BIGINT NOT NULL,
    INDEX warm_phase (phase,expires_ms)
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;

CREATE TABLE IF NOT EXISTS rundock_owner (
    workspace_id CHAR(36) PRIMARY KEY,
    client_id VARCHAR(48) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=ascii COLLATE=ascii_bin;
