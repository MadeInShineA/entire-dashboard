-- Full commit messages (subject + body) can exceed 1024 chars; a single long one failed the whole sync

ALTER TABLE `checkpoint`
    MODIFY COLUMN `commit_message` TEXT NULL COMMENT 'Git commit message';
