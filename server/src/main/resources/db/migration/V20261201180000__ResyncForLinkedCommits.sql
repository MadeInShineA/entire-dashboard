-- Sync now also matches commits a checkpoint lists under linked_commits (commits without a trailer).
-- Forget the per-branch sync progress so the next sync rescans commits it already walked past.

DELETE FROM `checkpoint_sync_state`;
