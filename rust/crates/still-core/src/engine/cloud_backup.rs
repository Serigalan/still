//! The engine's side of backups in Signal's cloud. Everything here waits for the server.

use std::path::Path;
use std::sync::Arc;

use still_signal::cloud_backup::SignalBackupServer;
use still_store::account::{AccountDao, keys};

use super::{RunningSession, StillEngine, get_or_connect_unauth};
use crate::cloud_backup::{
    CloudBackup, CloudProblem, CloudState, CloudWritten, cloud_state, refresh_due,
};

fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as i64)
}

fn offline() -> CloudProblem {
    CloudProblem::Offline(still_signal::SignalError::Connect("not connected".into()))
}

impl StillEngine {
    /// Whether this device can keep cloud backups, and the last one written.
    pub fn cloud_backup_state(&self) -> CloudState {
        cloud_state(&self.store).unwrap_or_default()
    }

    /// Writes a backup to Signal's cloud, in place of the one before it.
    pub fn write_cloud_backup(&self, work_dir: &str) -> Result<CloudWritten, CloudProblem> {
        let work_dir = Path::new(work_dir).to_path_buf();
        let sess = self.running_session().ok_or_else(offline)?;
        let result = self.runtime.block_on(async {
            let server = self.backup_server(&sess).await?;
            let written = self.cloud_backup(&server).write(&work_dir).await?;
            self.note_cloud_backup(&sess, &server, true).await;
            Ok(written)
        });
        noted(result)
    }

    /// Reads the backup in Signal's cloud back in; returns how many messages were not there yet.
    pub fn read_cloud_backup(&self) -> Result<usize, CloudProblem> {
        let sess = self.running_session().ok_or_else(offline)?;
        let labels = self.labels.get();
        let events = Arc::clone(&self.events);
        let result = self.runtime.block_on(async {
            let server = self.backup_server(&sess).await?;
            self.cloud_backup(&server)
                .read(&labels, &mut |status| {
                    events.on_link_transfer_status(status.map(ToOwned::to_owned));
                })
                .await
        });
        self.events.on_link_transfer_status(None);
        self.events.on_data_changed();
        noted(result)
    }

    /// Reminds Signal of the backup if it is time to, so that it is not removed.
    pub fn refresh_cloud_backup(&self) -> Result<(), CloudProblem> {
        if !refresh_due(&self.store, now_ms())? {
            return Ok(());
        }
        let sess = self.running_session().ok_or_else(offline)?;
        noted(self.runtime.block_on(async {
            let server = self.backup_server(&sess).await?;
            self.cloud_backup(&server).refresh().await
        }))
    }

    /// Removes the backup from Signal's cloud.
    pub fn delete_cloud_backup(&self) -> Result<(), CloudProblem> {
        let sess = self.running_session().ok_or_else(offline)?;
        noted(self.runtime.block_on(async {
            let server = self.backup_server(&sess).await?;
            self.cloud_backup(&server).delete().await?;
            self.note_cloud_backup(&sess, &server, false).await;
            Ok(())
        }))
    }

    fn cloud_backup<'a>(
        &'a self,
        server: &'a SignalBackupServer,
    ) -> CloudBackup<'a, SignalBackupServer> {
        CloudBackup {
            store: &self.store,
            server,
            now_ms: now_ms(),
        }
    }

    async fn backup_server(
        &self,
        sess: &RunningSession,
    ) -> Result<SignalBackupServer, CloudProblem> {
        let account = sess
            .receive_loop
            .active_connection()
            .await
            .ok_or_else(offline)?;
        let anonymous = get_or_connect_unauth(&self.transport, &sess.unauth_ws)
            .await
            .ok_or_else(offline)?;
        Ok(SignalBackupServer {
            transport: Arc::clone(&self.transport),
            account,
            anonymous,
        })
    }

    /// Says in the account record that there are backups, or no longer; once is enough. The
    /// backup itself does not depend on it, so a failure only means another try next time.
    async fn note_cloud_backup(
        &self,
        sess: &RunningSession,
        server: &SignalBackupServer,
        on: bool,
    ) {
        let noted = self
            .store
            .with_conn(|conn| AccountDao::new(conn).get_string(keys::CLOUD_BACKUP_ANNOUNCED))
            .ok()
            .flatten();
        if on && noted.is_some() {
            return;
        }
        let written = sess
            .directory
            .note_cloud_backup(&server.account, &sess.send_queue, on)
            .await;
        let kept = written.and_then(|()| {
            Ok(self.store.with_conn(|conn| {
                let acct = AccountDao::new(conn);
                if on {
                    acct.put_str(keys::CLOUD_BACKUP_ANNOUNCED, "true")
                } else {
                    acct.remove(keys::CLOUD_BACKUP_ANNOUNCED)
                }
            })?)
        });
        if let Err(e) = kept {
            log::warn!("cloud backup not noted in storage service: {e}");
        }
    }
}

fn noted<T>(result: Result<T, CloudProblem>) -> Result<T, CloudProblem> {
    if let Err(e) = &result {
        log::warn!("cloud backup: {e:?}");
    }
    result
}
