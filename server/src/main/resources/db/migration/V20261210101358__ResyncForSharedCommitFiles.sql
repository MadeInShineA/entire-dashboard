-- In a commit shared by several checkpoints, every checkpoint Entire lists no files for was given all the files nobody
-- claimed, so their lines went to the latest of them. Sync now only gives it those its tool calls name.
-- Forget the per-branch sync progress so the next sync corrects existing checkpoints.

DELETE FROM `checkpoint_sync_state`;
