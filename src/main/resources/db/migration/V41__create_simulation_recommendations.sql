CREATE TABLE simulation_recommendations (
  id BIGINT NOT NULL AUTO_INCREMENT,
  owner_user_id BIGINT NOT NULL,
  candidate_user_id BIGINT NOT NULL,
  status VARCHAR(20) NOT NULL,
  recommendation_cycle_id BIGINT NULL,
  created_at DATETIME(6) NOT NULL,
  PRIMARY KEY (id),
  CONSTRAINT uk_simulation_recommendations_owner_candidate
    UNIQUE (owner_user_id, candidate_user_id),
  CONSTRAINT fk_simulation_recommendations_owner
    FOREIGN KEY (owner_user_id) REFERENCES users (id),
  CONSTRAINT fk_simulation_recommendations_candidate
    FOREIGN KEY (candidate_user_id) REFERENCES users (id),
  CONSTRAINT fk_simulation_recommendations_cycle
    FOREIGN KEY (recommendation_cycle_id) REFERENCES recommendation_cycles (id)
    ON DELETE SET NULL
);

CREATE INDEX idx_simulation_recommendations_owner_status
  ON simulation_recommendations (owner_user_id, status, id);
