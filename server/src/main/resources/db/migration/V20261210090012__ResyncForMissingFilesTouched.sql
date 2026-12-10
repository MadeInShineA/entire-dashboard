-- Entire leaves files_touched empty for some checkpoints (e.g. files edited by a script run in the shell). Sync now
-- takes their files from their commits. Forget the per-branch sync progress so the next sync fills existing ones.

DELETE FROM `checkpoint_sync_state`;
