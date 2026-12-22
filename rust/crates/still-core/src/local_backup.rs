//! Backups in Signal's on-device folder format, written and read by Still.
//!
//! Still writes a snapshot into a staging folder of its own; the app copies it into the folder
//! the user chose, so this module never needs to reach storage outside the app. Restoring goes
//! the other way: the app copies a snapshot's `metadata` and `main` in, then each media file.

use std::collections::{HashMap, HashSet};
use std::path::Path;

use still_signal::SignalError;
use still_signal::backup::{open_verified_backup_reader, validate_backup_archive_file};
use still_signal::cipher::parse_aci;
use still_signal::local_backup::{LocalBackupKey, LocalMedia, files_list, open_media};
use still_store::StillStore;
use still_store::account::{AccountDao, keys};
use still_store::chats::ChatDao;

use crate::attachments::AttachmentManager;
use crate::history::{PendingMedia, import_archive_reader};
use crate::history_export::{ArchiveTarget, LocalFile, export_store_to_temp_file};
use crate::labels::Labels;
use crate::{CoreError, Result};

pub const METADATA_FILE: &str = "metadata";
pub const MAIN_FILE: &str = "main";
pub const FILES_FILE: &str = "files";
/// Below the staging folder: the media files the backup folder does not have yet.
pub const MEDIA_DIR: &str = "media";

/// A snapshot written to the staging folder.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WrittenBackup {
    pub messages: usize,
    /// Every media file the snapshot uses.
    pub media: Vec<String>,
    /// Those of them written to `media/` because the backup folder lacks them.
    pub new_media: Vec<String>,
}

/// Why a backup could not be written.
#[derive(Debug)]
pub enum BackupProblem {
    /// The account has no recovery key, so a backup could never be read again.
    NoKey,
    Failed(CoreError),
}

/// The account's recovery key, as Signal shows it: 64 characters in groups of four.
pub fn recovery_key(store: &StillStore) -> Result<Option<String>> {
    let pool = store
        .with_conn(|conn| AccountDao::new(conn).get_secret_string(keys::ACCOUNT_ENTROPY_POOL))?;
    Ok(pool.map(|p| still_signal::local_backup::format_recovery_key(&p)))
}

fn account_key(store: &StillStore) -> std::result::Result<LocalBackupKey, BackupProblem> {
    let pool = store
        .with_conn(|conn| AccountDao::new(conn).get_secret_string(keys::ACCOUNT_ENTROPY_POOL))?
        .ok_or(BackupProblem::NoKey)?;
    LocalBackupKey::parse(&pool).ok_or(BackupProblem::NoKey)
}

/// Writes a snapshot into `staging`: `metadata`, `main`, `files`, and under `media/` the files
/// whose names are not in `existing`. Checks the archive with Signal's validator.
pub async fn write_backup(
    store: &StillStore,
    attachments: &AttachmentManager,
    staging: &Path,
    existing: &HashSet<String>,
    is_cancelled: impl Fn() -> bool,
) -> std::result::Result<WrittenBackup, BackupProblem> {
    let key = account_key(store)?;
    let aci_str = store
        .with_conn(|conn| AccountDao::new(conn).aci())?
        .ok_or(SignalError::Config("backup without an account"))?;
    let aci = parse_aci(Some(&aci_str), None).ok_or(SignalError::Config("backup ACI invalid"))?;

    if staging.exists() {
        std::fs::remove_dir_all(staging).map_err(still_store::StoreError::from)?;
    }
    let media_dir = staging.join(MEDIA_DIR);
    std::fs::create_dir_all(&media_dir).map_err(still_store::StoreError::from)?;

    // 1. The files: each attachment Still has, under a name from its content.
    let rows = store.with_conn(|conn| ChatDao::new(conn).all_attachments())?;
    let mut local_files: HashMap<i64, LocalFile> = HashMap::new();
    let mut media: Vec<String> = Vec::new();
    let mut new_media: Vec<String> = Vec::new();
    let mut seen: HashSet<String> = HashSet::new();
    for row in rows {
        if is_cancelled() {
            return Err(SignalError::Transport("cancelled".into()).into());
        }
        let Some(path) = row.local_path.as_deref() else {
            continue;
        };
        let plain = match attachments.read_attachment_bytes(Path::new(path)) {
            Ok(p) => p,
            Err(e) => {
                log::warn!("attachment {} left out of the backup: {e}", row.id);
                continue;
            }
        };
        let Ok(size) = u32::try_from(plain.len()) else {
            continue;
        };
        let file = LocalMedia::of(&key, &plain);
        if seen.insert(file.name.clone()) {
            if !existing.contains(&file.name) {
                let wire = file.encrypt(&plain)?;
                std::fs::write(media_dir.join(&file.name), wire)
                    .map_err(still_store::StoreError::from)?;
                new_media.push(file.name.clone());
            }
            media.push(file.name.clone());
        }
        local_files.insert(row.id, LocalFile { media: file, size });
    }

    // 2. The archive, keyed like a transfer with the backup key.
    let (temp, stats, _) = export_store_to_temp_file(
        store,
        staging,
        &ArchiveTarget::Direct { key: key.bytes() },
        &local_files,
        &mut |_| {},
        &is_cancelled,
    )?;
    validate_backup_archive_file(temp.path(), key.bytes(), aci).await?;
    std::fs::rename(temp.path(), staging.join(MAIN_FILE)).map_err(still_store::StoreError::from)?;

    // 3. The two small files around it.
    std::fs::write(staging.join(METADATA_FILE), key.metadata(&aci))
        .map_err(still_store::StoreError::from)?;
    std::fs::write(
        staging.join(FILES_FILE),
        files_list(media.iter().map(String::as_str)),
    )
    .map_err(still_store::StoreError::from)?;

    Ok(WrittenBackup {
        messages: stats.messages,
        media,
        new_media,
    })
}

/// How reading a backup went.
#[derive(Debug)]
pub enum RestoreProblem {
    /// Not 64 letters and digits.
    InvalidKey,
    /// The key does not open this backup.
    WrongKey,
    /// The backup belongs to another Signal account.
    OtherAccount,
    /// Not a backup, or damaged.
    Damaged,
    Failed(CoreError),
}

macro_rules! failed_from {
    ($($problem:ty),+) => {$(
        impl From<CoreError> for $problem {
            fn from(e: CoreError) -> Self {
                Self::Failed(e)
            }
        }
        impl From<SignalError> for $problem {
            fn from(e: SignalError) -> Self {
                Self::Failed(e.into())
            }
        }
        impl From<still_store::StoreError> for $problem {
            fn from(e: still_store::StoreError) -> Self {
                Self::Failed(e.into())
            }
        }
    )+};
}
failed_from!(BackupProblem, RestoreProblem);

/// Imports a snapshot's `metadata` and `main`. Returns the number of messages and the media
/// still to be read from the backup folder.
pub fn read_backup<F>(
    store: &StillStore,
    recovery_key: &str,
    metadata: &[u8],
    main: &[u8],
    labels: &Labels,
    on_progress: &mut F,
) -> std::result::Result<(usize, Vec<PendingMedia>), RestoreProblem>
where
    F: FnMut(Option<&str>),
{
    let key = LocalBackupKey::parse(recovery_key).ok_or(RestoreProblem::InvalidKey)?;
    let aci_str = store
        .with_conn(|conn| AccountDao::new(conn).aci())?
        .ok_or(SignalError::Config("restore without an account"))?;
    let aci = parse_aci(Some(&aci_str), None).ok_or(SignalError::Config("restore ACI invalid"))?;
    let backup_id = key
        .backup_id_from_metadata(metadata)
        .map_err(|_| RestoreProblem::Damaged)?;
    let reader = open_verified_backup_reader(main, &key.secrets(backup_id))
        .map_err(|_| RestoreProblem::WrongKey)?;
    // The key opens it; the ID says whose it is.
    if backup_id != key.backup_id(&aci) {
        return Err(RestoreProblem::OtherAccount);
    }
    let mut pending = Vec::new();
    let messages =
        import_archive_reader(store, &aci_str, reader, labels, on_progress, &mut pending).map_err(
            |e| {
                log::warn!("backup import stopped: {e}");
                RestoreProblem::Damaged
            },
        )?;
    Ok((messages, pending))
}

/// Reads one media file of the backup folder into the attachments that use it. Returns how many
/// attachments it filled.
pub fn restore_media(
    store: &StillStore,
    attachments: &AttachmentManager,
    waiting: &[PendingMedia],
    wire: &[u8],
) -> Result<usize> {
    let mut filled = 0;
    for item in waiting {
        let plain = match open_media(
            wire,
            &item.local_key,
            item.size as usize,
            &item.plaintext_hash,
        ) {
            Ok(p) => p,
            Err(e) => {
                log::warn!("backup media {} not usable: {e}", item.name);
                continue;
            }
        };
        let Some(row) =
            store.with_conn(|conn| ChatDao::new(conn).attachment(item.attachment_id))?
        else {
            continue;
        };
        if attachments.store_plaintext(&row, &plain)? {
            filled += 1;
        }
    }
    Ok(filled)
}
