-- Files edited in a session were stored as the transcript names them, sometimes without their first folders
-- (MapView.vue next to web/src/views/MapView.vue), along with files outside the repository. Sync now stores their path
-- in the repository. Forget the per-branch sync progress so the next sync corrects existing sessions.

DELETE FROM `checkpoint_sync_state`;
