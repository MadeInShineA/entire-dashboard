-- Some sessions hold prompts but no reply of the agent (checkpoints made by hand from excerpts of a conversation):
-- record it, so they can be shown as incomplete.

ALTER TABLE `session`
    ADD COLUMN `prompts_only` BOOLEAN NULL COMMENT 'The transcript holds prompts but no reply of the agent; null when unknown' AFTER `prompt_preview`;

-- Forget the per-branch sync progress so the next sync fills it, and corrects the prompt of Codex sessions: the last
-- one was stored instead of the first
DELETE FROM `checkpoint_sync_state`;
