DELETE FROM recommendation_items;
DELETE FROM recommendation_batches;

ALTER TABLE recommendation_batches
    DROP INDEX idx_recommendation_batch_user_deleted,
    DROP COLUMN deleted_at,
    ADD COLUMN recommendation_cycle_id BIGINT NOT NULL AFTER user_id,
    ADD COLUMN status VARCHAR(20) NOT NULL AFTER generation_type,
    ADD COLUMN activated_at DATETIME(6) NULL AFTER created_at,
    ADD CONSTRAINT fk_recommendation_batches_cycle_id
        FOREIGN KEY (recommendation_cycle_id) REFERENCES recommendation_cycles (id);

CREATE UNIQUE INDEX uk_recommendation_batches_user_status
    ON recommendation_batches (user_id, status);

ALTER TABLE recommendation_items
    RENAME COLUMN simulation_requested TO is_simulation_requested;
