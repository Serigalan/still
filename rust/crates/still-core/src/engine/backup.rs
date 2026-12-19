//! The engine's side of backups in Signal's on-device folder format.

use std::collections::HashSet;
use std::path::Path;
use std::sync::Arc;

use super::StillEngine;
use crate::attachments::AttachmentManager;
use crate::local_backup::{
    BackupProblem, MAIN_FILE, METADATA_FILE, RestoreProblem, read_backup, recovery_key,
    restore_media, write_backup,
};

/// How writing a snapshot to the staging folder went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BackupWrite {
    Written {
        messages: usize,
        media: Vec<String>,
        new_media: Vec<String>,
    },
    /// The account has no recovery key.
    NoKey,
    Failed,
}

/// How reading a snapshot went.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BackupRead {
    /// Imported; these media files are to be handed in next.
    Read {
        messages: usize,
        media: Vec<String>,
    },
    InvalidKey,
    WrongKey,
    OtherAccount,
    Damaged,
    Failed,
}

impl StillEngine {
    fn backup_attachments(&self) -> AttachmentManager {
        AttachmentManager::new(
            self.store.clone(),
            Arc::clone(&self.transport),
            self.attachments_dir.clone(),
        )
    }

    /// The account's recovery key in groups of four; `None` when Still does not have it.
    pub fn recovery_key(&self) -> Option<String> {
        recovery_key(&self.store).ok().flatten()
    }

    /// Writes a snapshot to `staging`; files named in `existing` are in the backup folder
    /// already and are not written again. Works without a connection.
    pub fn write_local_backup(&self, staging: &str, existing: Vec<String>) -> BackupWrite {
        let existing: HashSet<String> = existing.into_iter().collect();
        let attachments = self.backup_attachments();
        let staging = Path::new(staging).to_path_buf();
        let result = self.runtime.block_on(write_backup(
            &self.store,
            &attachments,
            &staging,
            &existing,
            || false,
        ));
        match result {
            Ok(w) => BackupWrite::Written {
                messages: w.messages,
                media: w.media,
                new_media: w.new_media,
            },
            Err(BackupProblem::NoKey) => BackupWrite::NoKey,
            Err(BackupProblem::Failed(e)) => {
                log::warn!("backup not written: {e}");
                BackupWrite::Failed
            }
        }
    }

    /// Imports the `metadata` and `main` the app copied into `staging`.
    pub fn read_local_backup(&self, staging: &str, recovery_key: &str) -> BackupRead {
        let dir = Path::new(staging);
        let (Ok(metadata), Ok(main)) = (
            std::fs::read(dir.join(METADATA_FILE)),
            std::fs::read(dir.join(MAIN_FILE)),
        ) else {
            return BackupRead::Damaged;
        };
        let labels = self.labels.get();
        let events = Arc::clone(&self.events);
        let result = read_backup(
            &self.store,
            recovery_key,
            &metadata,
            &main,
            &labels,
            &mut |status| events.on_link_transfer_status(status.map(ToOwned::to_owned)),
        );
        self.events.on_link_transfer_status(None);
        match result {
            Ok((messages, pending)) => {
                let mut waiting = self.backup_media.lock().unwrap_or_else(|e| e.into_inner());
                waiting.clear();
                for item in pending {
                    waiting.entry(item.name.clone()).or_default().push(item);
                }
                let mut media: Vec<String> = waiting.keys().cloned().collect();
                media.sort();
                self.events.on_data_changed();
                BackupRead::Read { messages, media }
            }
            Err(RestoreProblem::InvalidKey) => BackupRead::InvalidKey,
            Err(RestoreProblem::WrongKey) => BackupRead::WrongKey,
            Err(RestoreProblem::OtherAccount) => BackupRead::OtherAccount,
            Err(RestoreProblem::Damaged) => BackupRead::Damaged,
            Err(RestoreProblem::Failed(e)) => {
                log::warn!("backup not read: {e}");
                BackupRead::Failed
            }
        }
    }

    /// Reads one media file the app copied out of the backup folder; the copy is removed.
    pub fn restore_backup_media(&self, name: &str, path: &str) -> bool {
        let waiting = self
            .backup_media
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(name);
        let wire = std::fs::read(path);
        let _ = std::fs::remove_file(path);
        let (Some(waiting), Ok(wire)) = (waiting, wire) else {
            return false;
        };
        let attachments = self.backup_attachments();
        match restore_media(&self.store, &attachments, &waiting, &wire) {
            Ok(n) => n > 0,
            Err(e) => {
                log::warn!("backup media not restored: {e}");
                false
            }
        }
    }

    /// Ends a restore: media not handed in stay as they are, without a file.
    pub fn finish_backup_restore(&self) {
        self.backup_media
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clear();
        self.events.on_data_changed();
    }
}
