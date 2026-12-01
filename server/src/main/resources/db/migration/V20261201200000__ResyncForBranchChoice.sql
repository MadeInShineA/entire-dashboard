-- Sync now picks a checkpoint's branch by a fixed rule (default branch first, then the branch where its commit
-- is closest to the tip) instead of whichever branch was walked last, and drops branches deleted on the remote.
-- Forget the per-branch sync progress so the next sync re-evaluates every checkpoint.

DELETE FROM `checkpoint_sync_state`;
