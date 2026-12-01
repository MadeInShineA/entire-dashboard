-- Checkpoints from newer Entire CLI versions were saved without a branch (their metadata.json has none).
-- Forget the per-branch sync progress so the next sync rescans every commit and fills it in.

DELETE FROM `checkpoint_sync_state`;
