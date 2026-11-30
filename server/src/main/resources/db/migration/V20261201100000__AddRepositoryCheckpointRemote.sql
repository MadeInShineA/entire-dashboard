-- Entire CLI can push checkpoints to a separate repository (settings: strategy_options.checkpoint_remote),
-- typically a private one next to a public code repository. Record where they live.

ALTER TABLE `repository`
    ADD COLUMN `checkpoint_web_url`      VARCHAR(255) NULL COMMENT 'Separate repository holding the Entire checkpoints; NULL when they live in this repository' AFTER `access_token`,
    ADD COLUMN `checkpoint_access_token` VARCHAR(255) NULL COMMENT 'Access token for checkpoint_web_url; NULL reuses access_token' AFTER `checkpoint_web_url`;
