package com.mzfuture.entire.gitrepo.entity;

import com.mzfuture.entire.gitrepo.enums.RepositoryPlatform;
import com.mzfuture.entire.common.entity.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "repository")
public class Repo extends BaseEntity {
    private String name;

    private String webUrl;

    @Enumerated(EnumType.STRING)
    private RepositoryPlatform platform;

    private String accessToken;

    /// Separate repository holding the Entire checkpoints (Entire CLI `checkpoint_remote` setting), e.g.
    /// https://github.com/user/repo-checkpoints. Null/blank means checkpoints live in this repository itself.
    private String checkpointWebUrl;

    /// Access token for {@link #checkpointWebUrl}; null/blank reuses {@link #accessToken}
    private String checkpointAccessToken;

    /// Last successful checkpoint sync time (Unix milliseconds), null means never synced
    private Long lastSuccessfulSyncAt;
}
