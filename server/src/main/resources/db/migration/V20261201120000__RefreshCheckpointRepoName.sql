-- checkpoint.repo_name is a copy of repository.name taken at sync time and was not updated on rename,
-- which listed a renamed repository twice in the checkpoint filter. Renames now propagate; fix old rows.

UPDATE `checkpoint` c
    JOIN `repository` r ON r.id = c.repo_id
SET c.repo_name = r.name
WHERE c.repo_name IS NULL OR c.repo_name <> r.name;
