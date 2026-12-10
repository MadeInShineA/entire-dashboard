-- Only the first line of a session's prompt was kept, in 512 characters: a longer line failed the whole sync.
-- Store the complete prompt.

ALTER TABLE `session`
    MODIFY COLUMN `prompt_preview` MEDIUMTEXT NULL COMMENT 'Complete prompt the session''s part of the conversation opens with';

-- Forget the per-branch sync progress so the next sync stores the complete prompt of existing sessions too
DELETE FROM `checkpoint_sync_state`;
