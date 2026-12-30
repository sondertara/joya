CREATE TABLE IF NOT EXISTS boot_init_check (
    id BIGINT PRIMARY KEY,
    label VARCHAR(64)
);
INSERT INTO boot_init_check (id, label) VALUES (1, 'initialized');
