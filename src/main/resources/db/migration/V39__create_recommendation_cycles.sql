CREATE TABLE `recommendation_cycles` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` bigint NOT NULL,
  `start_random_key` bigint NOT NULL,
  `start_user_id` bigint NOT NULL,
  `cursor_random_key` bigint NOT NULL,
  `cursor_user_id` bigint NOT NULL,
  `is_wrapped` tinyint(1) NOT NULL DEFAULT 0,
  `status` varchar(20) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `completed_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_recommendation_cycles_user_status` (`user_id`, `status`),
  CONSTRAINT `fk_recommendation_cycles_user_id`
    FOREIGN KEY (`user_id`) REFERENCES `users` (`id`)
);
