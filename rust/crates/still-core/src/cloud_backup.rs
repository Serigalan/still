//! Backups in Signal's cloud, written while this is the account's main device.
//!
//! One archive per account, replaced by each new one, in the format and at the place where
//! Signal's own apps keep theirs, so that any of them can restore it with the recovery key. It
//! holds the messages; no media is stored with it, but files Signal still has from sending them
//! (45 days) can be loaded after a restore, as with Signal's free backups.
//!
//! Each archive needs a token from Signal's enclave besides the recovery key. The enclave keeps
//! one token at a time, so the order here matters: the secret for the next backup replaces the
//! old one only once the archive made with it is uploaded. Until then the archive before it can
//! still be opened.

use std::path::Path;
use std::time::Duration;

use bytes::Bytes;
use libsignal_account_keys::AccountEntropyPool;
use libsignal_net::auth::Auth as SvrAuth;
use still_signal::SignalError;
use still_signal::backup::{
    derive_cloud_backup_secrets, open_verified_backup_reader, split_cloud_backup,
    validate_cloud_backup_file,
};
use still_signal::cipher::parse_aci;
use still_signal::cloud_backup::{
    Access, BackupClient, BackupKeys, BackupServer, DAY_SECS, DayCredential, TokenError,
    credentials_from_json, credentials_to_json, token_is_lost,
};
use still_store::StillStore;
use still_store::account::{AccountDao, keys};
use zeroize::Zeroizing;

use crate::CoreError;
use crate::history::import_archive_reader;
use crate::history_export::{ArchiveTarget, export_store_to_temp_file};
use crate::labels::Labels;

/// Signal removes a backup it has not heard of for 30 days; once a week is plenty.
const REFRESH_AFTER_MS: i64 = 7 * 24 * 60 * 60 * 1000;

/// Why something with the cloud backup did not work.
#[derive(Debug)]
pub enum CloudProblem {
    /// Only the account's main device may keep backups.
    NotMain,
    /// The account has no recovery key, so a backup could never be read again.
    NoKey,
    /// No connection, or none good enough.
    Offline(SignalError),
    /// Signal asks to wait.
    Wait(Duration),
    /// Larger than Signal takes.
    TooLarge,
    /// There is no backup to read.
    NoBackup,
    /// There is one, but its token is gone or it is damaged.
    Unreadable,
    Failed(CoreError),
}

impl From<SignalError> for CloudProblem {
    fn from(e: SignalError) -> Self {
        match e {
            SignalError::RateLimited(wait) => Self::Wait(wait),
            SignalError::HttpStatus { status: 413, .. } => Self::TooLarge,
            e @ (SignalError::Transport(_) | SignalError::Connect(_)) => Self::Offline(e),
            e @ SignalError::HttpStatus {
                status: 500..=599, ..
            } => Self::Offline(e),
            e => Self::Failed(e.into()),
        }
    }
}

impl From<CoreError> for CloudProblem {
    fn from(e: CoreError) -> Self {
        Self::Failed(e)
    }
}

impl From<still_store::StoreError> for CloudProblem {
    fn from(e: still_store::StoreError) -> Self {
        Self::Failed(e.into())
    }
}

type Result<T> = std::result::Result<T, CloudProblem>;

/// A finished cloud backup.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CloudWritten {
    pub messages: usize,
    pub bytes: u64,
}

/// What the settings show.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct CloudState {
    /// This is the main device, and it has the recovery key.
    pub available: bool,
    /// When the last backup was written, in milliseconds; 0 for never.
    pub at: i64,
    pub bytes: i64,
}

pub fn cloud_state(store: &StillStore) -> crate::Result<CloudState> {
    Ok(store.with_conn(|conn| {
        let acct = AccountDao::new(conn);
        Ok(CloudState {
            available: acct.device_id()? == 1
                && acct
                    .get_secret_string(keys::ACCOUNT_ENTROPY_POOL)?
                    .is_some(),
            at: acct.get_i64(keys::CLOUD_BACKUP_AT)?.unwrap_or(0),
            bytes: acct.get_i64(keys::CLOUD_BACKUP_BYTES)?.unwrap_or(0),
        })
    })?)
}

/// True if there is a backup Signal should be reminded of.
pub fn refresh_due(store: &StillStore, now_ms: i64) -> crate::Result<bool> {
    Ok(store.with_conn(|conn| {
        let acct = AccountDao::new(conn);
        let seen = acct.get_i64(keys::CLOUD_BACKUP_SEEN)?;
        Ok(acct.device_id()? == 1 && seen.is_some_and(|at| now_ms - at >= REFRESH_AFTER_MS))
    })?)
}

/// The account's backup in Signal's cloud.
pub struct CloudBackup<'a, S: BackupServer> {
    pub store: &'a StillStore,
    pub server: &'a S,
    pub now_ms: i64,
}

impl<S: BackupServer> CloudBackup<'_, S> {
    /// Writes a new backup, in place of the one there may be.
    pub async fn write(&self, work_dir: &Path) -> Result<CloudWritten> {
        let keys = self.keys()?;
        let client = self.client(&keys);
        let auth = self
            .with_access(&client, async |access| client.token_auth(access).await)
            .await?;
        let secret = self.secret(&client, &auth).await?;
        let stored = match self
            .server
            .store_token(&auth, &keys.messages, &secret)
            .await
        {
            Ok(stored) => stored,
            Err(e) => {
                if token_is_lost(&e) {
                    // The secret is of no use; the next try looks at what is stored instead.
                    self.forget(&[keys::CLOUD_BACKUP_SECRET])?;
                }
                return Err(token_problem(e));
            }
        };

        let (temp, stats, aci) = export_store_to_temp_file(
            self.store,
            work_dir,
            &ArchiveTarget::Cloud {
                key: &keys.messages,
                token: &stored.forward_secrecy_token,
                metadata: &stored.metadata.0,
            },
            &Default::default(),
            &mut |_| {},
            &|| false,
        )?;
        // By Signal's own reader. What it refuses would be refused on the day it is needed.
        validate_cloud_backup_file(
            temp.path(),
            &keys.messages,
            &stored.forward_secrecy_token,
            aci,
        )
        .await
        .map_err(|e| CloudProblem::Failed(e.into()))?;
        let archive =
            Bytes::from(std::fs::read(temp.path()).map_err(still_store::StoreError::from)?);
        let bytes = archive.len() as u64;
        self.with_access(&client, async |access| {
            client.upload(access, archive.clone()).await
        })
        .await?;

        self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            acct.put_bytes(keys::CLOUD_BACKUP_SECRET, &stored.next_backup_data.0)?;
            acct.put_i64(keys::CLOUD_BACKUP_AT, self.now_ms)?;
            acct.put_i64(keys::CLOUD_BACKUP_BYTES, bytes as i64)?;
            acct.put_i64(keys::CLOUD_BACKUP_SEEN, self.now_ms)
        })?;
        log::info!("Cloud backup written ({bytes} bytes)");
        Ok(CloudWritten {
            messages: stats.messages,
            bytes,
        })
    }

    /// Reads the backup back in and returns the number of messages that were not there.
    pub async fn read<F>(&self, labels: &Labels, on_progress: &mut F) -> Result<usize>
    where
        F: FnMut(Option<&str>),
    {
        let keys = self.keys()?;
        let client = self.client(&keys);
        let archive = self
            .with_access(&client, async |access| client.stored_archive(access).await)
            .await?
            .ok_or(CloudProblem::NoBackup)?;
        let (metadata, encrypted) = split_cloud_backup(&archive)
            .ok()
            .flatten()
            .ok_or(CloudProblem::Unreadable)?;
        let auth = self
            .with_access(&client, async |access| client.token_auth(access).await)
            .await?;
        let restored = match self
            .server
            .restore_token(&auth, &keys.messages, metadata)
            .await
        {
            Ok(restored) => restored,
            Err(e) if token_is_lost(&e) => return Err(CloudProblem::Unreadable),
            Err(e) => return Err(token_problem(e)),
        };
        self.store.with_conn(|conn| {
            AccountDao::new(conn).put_bytes(keys::CLOUD_BACKUP_SECRET, &restored.next_backup_data.0)
        })?;
        let secrets = derive_cloud_backup_secrets(
            &keys.messages,
            &keys.messages.derive_backup_id(&keys.aci),
            &restored.forward_secrecy_token,
        );
        let reader = open_verified_backup_reader(encrypted, &secrets)
            .map_err(|_| CloudProblem::Unreadable)?;
        let mut files = Vec::new();
        import_archive_reader(
            self.store,
            &keys.aci.service_id_string(),
            reader,
            labels,
            on_progress,
            &mut files,
        )
        .map_err(|e| {
            log::warn!("cloud backup import stopped: {e}");
            CloudProblem::Unreadable
        })
    }

    /// Tells Signal that the backup is still wanted.
    pub async fn refresh(&self) -> Result<()> {
        let keys = self.keys()?;
        let client = self.client(&keys);
        self.with_access(&client, async |access| client.refresh(access).await)
            .await?;
        self.store.with_conn(|conn| {
            AccountDao::new(conn).put_i64(keys::CLOUD_BACKUP_SEEN, self.now_ms)
        })?;
        Ok(())
    }

    /// Removes the backup from Signal's cloud, and everything kept here for it.
    pub async fn delete(&self) -> Result<()> {
        let keys = self.keys()?;
        let client = self.client(&keys);
        self.with_access(&client, async |access| client.delete(access).await)
            .await?;
        self.forget(ALL_VALUES)?;
        log::info!("Cloud backup deleted");
        Ok(())
    }

    fn client<'c>(&'c self, keys: &'c BackupKeys) -> BackupClient<'c, S> {
        BackupClient {
            server: self.server,
            keys,
        }
    }

    /// The account's backup keys. Values kept for another recovery key are dropped.
    fn keys(&self) -> Result<BackupKeys> {
        let (device_id, aci, pool, media_root) = self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            let device_id = acct.device_id()?;
            let media_root = match acct.get_bytes(keys::MEDIA_ROOT_BACKUP_KEY)? {
                Some(bytes) if bytes.len() == 32 => bytes,
                // As when a device is linked: made once, then the account's for good.
                _ => {
                    let mut made = Zeroizing::new(vec![0u8; 32]);
                    rand::RngCore::fill_bytes(&mut rand::rng(), &mut made);
                    if device_id == 1 {
                        acct.put_bytes(keys::MEDIA_ROOT_BACKUP_KEY, &made)?;
                    }
                    made
                }
            };
            Ok((
                device_id,
                acct.aci()?,
                acct.get_secret_string(keys::ACCOUNT_ENTROPY_POOL)?,
                media_root,
            ))
        })?;
        if device_id != 1 {
            return Err(CloudProblem::NotMain);
        }
        let pool: AccountEntropyPool = pool
            .and_then(|p| p.parse().ok())
            .ok_or(CloudProblem::NoKey)?;
        let aci = parse_aci(aci.as_deref(), None)
            .ok_or(SignalError::Config("cloud backup without an account"))?;
        let media_root = media_root.as_slice().try_into().expect("32 bytes");
        let keys = BackupKeys::new(&pool, media_root, aci);
        let id = keys.id();
        self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            if acct.get_string(keys::CLOUD_BACKUP_ID)?.as_deref() != Some(&id) {
                for key in ALL_VALUES {
                    acct.remove(key)?;
                }
                acct.put_str(keys::CLOUD_BACKUP_ID, &id)?;
            }
            Ok(())
        })?;
        Ok(keys)
    }

    /// Does `work` with today's credential. If Signal refuses it, as after another device was the
    /// main one for a while, everything is set up again and `work` tried once more.
    async fn with_access<T>(
        &self,
        client: &BackupClient<'_, S>,
        work: impl AsyncFn(&Access) -> still_signal::Result<T>,
    ) -> Result<T> {
        let access = self.access(client).await?;
        match work(&access).await {
            Err(SignalError::HttpStatus {
                status: 401 | 403, ..
            }) => {
                log::info!("cloud backup credential refused; setting up again");
                self.forget(&[keys::CLOUD_BACKUP_READY, keys::CLOUD_BACKUP_CREDENTIALS])?;
                let access = self.access(client).await?;
                Ok(work(&access).await?)
            }
            done => Ok(done?),
        }
    }

    async fn access(&self, client: &BackupClient<'_, S>) -> Result<Access> {
        let today = (self.now_ms.max(0) as u64 / 1000) / DAY_SECS * DAY_SECS;
        let of_today = |days: &[DayCredential]| {
            days.iter()
                .find(|day| day.redemption_time == today)
                .and_then(|day| client.access(day).ok())
        };
        let (ready, saved) = self.store.with_conn(|conn| {
            let acct = AccountDao::new(conn);
            Ok((
                acct.get_string(keys::CLOUD_BACKUP_READY)?.as_deref() == Some("true"),
                acct.get_string(keys::CLOUD_BACKUP_CREDENTIALS)?,
            ))
        })?;
        if ready
            && let Some(access) = saved.and_then(|json| of_today(&credentials_from_json(&json)))
        {
            return Ok(access);
        }

        // An account that had backups before is committed already, and mostly to these keys.
        let mut days = client.credentials(today).await?;
        let mut access = days.as_deref().and_then(of_today);
        if access.is_none() {
            client.commit_ids(days.is_none()).await?;
            days = client.credentials(today).await?;
            access = days.as_deref().and_then(of_today);
        }
        let access = access.ok_or(SignalError::Verification("backup credential"))?;
        if !ready {
            client.set_public_key(&access).await?;
        }
        self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            acct.put_str(keys::CLOUD_BACKUP_READY, "true")?;
            acct.put_str(
                keys::CLOUD_BACKUP_CREDENTIALS,
                &credentials_to_json(&days.unwrap_or_default()),
            )
        })?;
        Ok(access)
    }

    /// The secret the next token builds on: that of the last backup written or read here, or that
    /// of the one another device left in the cloud. Only where there is none does a new row begin.
    async fn secret(
        &self,
        client: &BackupClient<'_, S>,
        auth: &SvrAuth,
    ) -> Result<Zeroizing<Vec<u8>>> {
        if let Some(secret) = self
            .store
            .with_conn(|conn| AccountDao::new(conn).get_bytes(keys::CLOUD_BACKUP_SECRET))?
        {
            return Ok(secret);
        }
        let metadata = self
            .with_access(client, async |access| client.stored_metadata(access).await)
            .await?;
        let taken_over = match metadata {
            None => None,
            Some(metadata) => {
                match self
                    .server
                    .restore_token(auth, &client.keys.messages, &metadata)
                    .await
                {
                    Ok(restored) => Some(restored.next_backup_data),
                    Err(e) if token_is_lost(&e) => None,
                    // Its token may be there: a new row now would lose that backup.
                    Err(e) => return Err(token_problem(e)),
                }
            }
        };
        let secret = taken_over.unwrap_or_else(|| self.server.first_secret(&client.keys.messages));
        self.store.with_conn(|conn| {
            AccountDao::new(conn).put_bytes(keys::CLOUD_BACKUP_SECRET, &secret.0)
        })?;
        Ok(Zeroizing::new(secret.0))
    }

    fn forget(&self, names: &[&str]) -> Result<()> {
        self.store.transaction(|conn| {
            let acct = AccountDao::new(conn);
            names.iter().try_for_each(|name| acct.remove(name))
        })?;
        Ok(())
    }
}

/// Everything kept for a cloud backup but the ID it belongs to.
const ALL_VALUES: &[&str] = &[
    keys::CLOUD_BACKUP_READY,
    keys::CLOUD_BACKUP_CREDENTIALS,
    keys::CLOUD_BACKUP_SECRET,
    keys::CLOUD_BACKUP_AT,
    keys::CLOUD_BACKUP_BYTES,
    keys::CLOUD_BACKUP_SEEN,
];

fn token_problem(e: TokenError) -> CloudProblem {
    match e {
        TokenError::RateLimited(later) => {
            CloudProblem::Wait(Duration::from_secs(u64::from(later.retry_after_seconds)))
        }
        TokenError::Connect(_)
        | TokenError::Service(_)
        | TokenError::AllConnectionAttemptsFailed => {
            CloudProblem::Offline(SignalError::Connect(e.to_string()))
        }
        e => {
            log::warn!("backup enclave: {e}");
            CloudProblem::Failed(SignalError::Verification("backup enclave").into())
        }
    }
}

#[cfg(test)]
mod tests;
