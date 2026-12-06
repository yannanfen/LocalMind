-- VR-02 / VR-03: token usage columns required by ChatPersistenceService and AiBudgetService.
-- Idempotent: MySQL 8 has no "ADD COLUMN IF NOT EXISTS", so each column is guarded
-- with information_schema before a dynamically prepared ALTER.

SET @add_total_tokens = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE ai_usage ADD COLUMN total_tokens INT NOT NULL DEFAULT 0 AFTER completion_tokens',
        'SELECT 1'
    )
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'ai_usage'
      AND COLUMN_NAME = 'total_tokens'
);
PREPARE add_total_tokens_stmt FROM @add_total_tokens;
EXECUTE add_total_tokens_stmt;
DEALLOCATE PREPARE add_total_tokens_stmt;

SET @add_estimated = (
    SELECT IF(
        COUNT(*) = 0,
        'ALTER TABLE ai_usage ADD COLUMN estimated TINYINT(1) NOT NULL DEFAULT 0 AFTER total_tokens',
        'SELECT 1'
    )
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'ai_usage'
      AND COLUMN_NAME = 'estimated'
);
PREPARE add_estimated_stmt FROM @add_estimated;
EXECUTE add_estimated_stmt;
DEALLOCATE PREPARE add_estimated_stmt;

-- Backfill historical rows so SUM(total_tokens) matches the old prompt+completion metric.
UPDATE ai_usage
SET total_tokens = prompt_tokens + completion_tokens
WHERE total_tokens = 0
  AND (prompt_tokens > 0 OR completion_tokens > 0);
