-- The lines of a squash merge were shared between all its checkpoints. Sync now reads the pull request's original
-- commits and credits each checkpoint with its own. Forget the per-branch sync progress so the next sync does it for
-- the pull requests already merged.

DELETE FROM `checkpoint_sync_state`;
